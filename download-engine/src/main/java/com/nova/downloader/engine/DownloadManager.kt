package com.nova.downloader.engine

import com.nova.downloader.core.ErrorKind
import com.nova.downloader.core.Errors
import com.nova.downloader.core.FileTypes
import com.nova.downloader.core.MediaKind
import com.nova.downloader.core.NovaException
import com.nova.downloader.core.NovaSettings
import com.nova.downloader.core.SettingsRepository
import com.nova.downloader.core.Transport
import com.nova.downloader.database.DownloadDao
import com.nova.downloader.database.DownloadEntity
import com.nova.downloader.database.DownloadStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/** Ekranda saniyede birkaç kez değişen değerler; veritabanını yormamak için bellekte tutulur. */
data class LiveProgress(
    val done: Long, val total: Long, val speed: Long = 0, val processing: Boolean = false,
    /** Doluysa ilerleme bayt değil adettir (ZIP paketleri). */
    val bytes: Long? = null,
    /** Dönüştürme: ilerleme bayt değil bindelik orandır. */
    val ratio: Boolean = false
) {
    val fraction: Float? get() = if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else null
    val etaSec: Long? get() = if (bytes == null && !ratio && total > 0 && speed > 0) (total - done).coerceAtLeast(0) / speed else null
}

/** Son istenen indirmelerin özeti: ekranda "3/5 iniyor", bitince "5 dosya indirildi" olarak görünür. */
data class Tray(val pending: Set<Long>, val done: Int = 0, val failed: Int = 0, val name: String = "", /** Hepsi telefondaki dosyaların dönüştürülmesi. */ val convert: Boolean = false) {
    val total get() = pending.size + done + failed
    val finished get() = pending.isEmpty()
}

/** Kuyruğu arka planda çalıştıracak mekanizma (WorkManager). */
interface QueueLauncher {
    fun launch()
    /** Ağ gerektirmeyen dönüştürme kuyruğu. */
    fun launchConvert() {}
}

interface Connectivity { fun online(): Boolean }

/** Görev bittiğinde bildirim gösterir. */
interface DownloadEvents {
    /** [note]: dosya hazır ama kullanıcının bilmesi gereken bir eksik var. */
    fun done(item: DownloadEntity, note: String? = null)
    fun failed(item: DownloadEntity, message: String)
}

class WorkDirs(private val root: File) {
    fun of(id: Long) = File(root, "is/$id")
    val base: File get() = File(root, "is")
}

/** Video, görsel ve dosya bölümlerinin ortak merkezi kuyruğu. */
@Singleton
class DownloadManager @Inject constructor(
    private val dao: DownloadDao,
    private val http: HttpDownloader,
    private val yt: YtDlpTask,
    private val bundle: BundleTask,
    private val publisher: Publisher,
    private val settings: SettingsRepository,
    private val limiter: SpeedLimiter,
    private val dirs: WorkDirs,
    private val launcher: QueueLauncher,
    private val connectivity: Connectivity,
    private val events: DownloadEvents,
    private val tagger: AudioTagger,
    private val converter: Converter
) {
    /** Dönüştürmeler ağ beklemesin ve indirmelere takılmasın diye ayrı sırada, teker teker çalışır. */
    private class Lane(val convert: Boolean) {
        val jobs = ConcurrentHashMap<Long, Job>()
        val signal = Channel<Unit>(Channel.CONFLATED)
        @Volatile var looping = false
    }
    private val lanes = listOf(Lane(false), Lane(true))
    private val gate = Mutex()
    private suspend fun stop(id: Long) = lanes.forEach { it.jobs[id]?.cancelAndJoin() }
    private fun wake() = lanes.forEach { it.signal.trySend(Unit) }

    private val _live = MutableStateFlow<Map<Long, LiveProgress>>(emptyMap())
    val live: StateFlow<Map<Long, LiveProgress>> = _live

    private val _tray = MutableStateFlow<Tray?>(null)
    val tray: StateFlow<Tray?> = _tray
    /** Bitmiş özet ekranda yeterince kaldı. */
    fun dismissTray(seen: Tray) { _tray.compareAndSet(seen, null) }
    private fun settle(id: Long, change: (Tray) -> Tray = { it }) = _tray.update { t ->
        if (t == null || id !in t.pending) t else change(t.copy(pending = t.pending - id)).takeIf { it.total > 0 }
    }

    /**
     * İstenen dosyalardan hangilerinin kaydedilecekleri klasörde zaten durduğu; bulunmayan için null.
     * Geçmişe değil klasörün kendisine bakılır: silinen dosya sayılmaz, geçmişi temizlemek sonucu değiştirmez.
     */
    suspend fun twins(items: List<DownloadEntity>): List<Stored?> {
        val s = settings.settings.first()
        if (!s.warnTwin || items.isEmpty()) return items.map { null }
        val folders = items.map { s.folderFor(it.kind) }.distinct().associateWith { publisher.stored(it) }
        return withContext(Dispatchers.Default) {
            val dates = listOf(false, true).associateWith { dated -> folders.mapValues { Twins.index(it.value, dated) } }
            items.map { i -> ("{tarih}" in if (i.kind == MediaKind.IMAGE || i.kind == MediaKind.GALLERY) s.imageTemplate else s.videoTemplate).let { dated -> Twins.find(dates.getValue(dated).getValue(s.folderFor(i.kind)), i, dated) } }
        }
    }

    suspend fun enqueue(items: List<DownloadEntity>) {
        if (items.isEmpty()) return
        val ids = dao.insert(items)
        _tray.update { t -> items.all { it.transport == Transport.CONVERT }.let { c -> if (t == null || t.finished) Tray(ids.toSet(), convert = c) else t.copy(pending = t.pending + ids, convert = t.convert && c) } }
        kick()
    }

    /** Döngü çalışıyorsa uyandırır, çalışmıyorsa arka plan işini başlatır. */
    suspend fun kick() = gate.withLock {
        lanes.forEach { l -> if (l.looping) l.signal.trySend(Unit) else if (dao.queued(l.convert) > 0) { if (l.convert) launcher.launchConvert() else launcher.launch() } }
    }

    suspend fun pause(id: Long) {
        // Önce durum yazılır; iptal edilen görev kendini yeniden kuyruğa koymaz.
        dao.setStatus(id, DownloadStatus.PAUSED)
        stop(id)
        settle(id)
        wake()
    }

    suspend fun resume(id: Long) { dao.setStatus(id, DownloadStatus.QUEUED); kick() }

    /** Dönüştürmeler kaldığı yerden süremediği için bundan etkilenmez. */
    suspend fun pauseAll() {
        dao.pauseDownloads()
        lanes[0].jobs.values.toList().forEach { it.cancelAndJoin() }
        _tray.value?.pending?.forEach { if (dao.get(it)?.status == DownloadStatus.PAUSED) settle(it) }
        wake()
    }

    suspend fun resumeAll() { dao.moveAll(listOf(DownloadStatus.PAUSED), DownloadStatus.QUEUED); kick() }

    /** İndirmeyi ve yarım dosyalarını siler. */
    suspend fun cancel(id: Long) {
        dao.setStatus(id, DownloadStatus.PAUSED)
        stop(id)
        dao.delete(listOf(id))
        settle(id)
        withContext(Dispatchers.IO) { dirs.of(id).deleteRecursively() }
        wake()
    }

    suspend fun prioritize(id: Long) {
        val top = dao.observeActive().first().maxOfOrNull { it.priority } ?: 0
        dao.setPriority(id, top + 1)
    }

    suspend fun deleteFinished(items: List<DownloadEntity>, alsoFiles: Boolean) {
        if (alsoFiles) items.forEach { it.fileUri?.let { u -> publisher.delete(u) } }
        dao.delete(items.map { it.id })
    }

    /** Uygulama kapanınca yarıda kalanları toparlar. */
    suspend fun recover() {
        lanes.filter { !it.looping }.forEach { if (dao.runningIds(it.convert).isNotEmpty()) dao.moveRunning(interrupted(), it.convert) }
        kick()
    }

    /** Hiçbir kayda ait olmayan yarım dosyaları siler; dönen değer boşaltılan bayttır. */
    suspend fun cleanLeftovers(): Long {
        val keep = dao.observeActive().first().map { it.id.toString() }.toSet()
        return withContext(Dispatchers.IO) {
            dirs.base.listFiles().orEmpty().filter { it.name !in keep }.sumOf { d ->
                val size = d.walkBottomUp().filter { it.isFile }.sumOf { it.length() }
                d.deleteRecursively(); size
            }
        }
    }

    private suspend fun interrupted() = if (settings.settings.first().autoResume) DownloadStatus.QUEUED else DownloadStatus.PAUSED

    /** Kuyruk boşalana kadar çalışır. true: ağ yüzünden bekleyen iş var, daha sonra yeniden çağrılmalı. */
    suspend fun runQueue(convert: Boolean = false): Boolean {
        val lane = lanes.first { it.convert == convert }
        val jobs = lane.jobs
        gate.withLock { if (lane.looping) return false; lane.looping = true }
        val waiting = ConcurrentHashMap.newKeySet<Long>()
        try {
            if (dao.runningIds(convert).isNotEmpty()) dao.moveRunning(interrupted(), convert)
            supervisorScope {
                val watcher = launch {
                    settings.settings.collect { limiter.bytesPerSecond = it.speedLimit; lane.signal.trySend(Unit) }
                }
                while (true) {
                    val s = settings.settings.first()
                    while (jobs.size < if (convert) 1 else imageSlots(s)) {
                        val next = dao.next(jobs.keys.toList() + waiting, convert) ?: break
                        if (next.kind != MediaKind.IMAGE && jobs.size >= s.maxConcurrent) break
                        dao.setStatus(next.id, DownloadStatus.RUNNING)
                        start(next, s, waiting, lane)
                    }
                    val finished = gate.withLock {
                        (jobs.isEmpty() && dao.next(waiting.toList(), convert) == null).also { if (it) lane.looping = false }
                    }
                    if (finished) break
                    lane.signal.receive()
                }
                watcher.cancel()
            }
        } finally {
            withContext(NonCancellable) { gate.withLock { lane.looping = false } }
        }
        return waiting.isNotEmpty()
    }

    /** Görseller küçüktür; zamanın çoğu bağlantı beklemekle geçtiği için iki katı birlikte iner. 1 seçildiyse sıra bozulmaz. */
    private fun imageSlots(s: NovaSettings) = if (s.maxConcurrent > 1) (s.maxConcurrent * 2).coerceAtMost(10) else 1

    private fun CoroutineScope.start(item: DownloadEntity, s: NovaSettings, waiting: MutableSet<Long>, lane: Lane) {
        val job = launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            try {
                execute(item, s)
            } catch (e: CancellationException) {
                withContext(NonCancellable) {
                    // Kullanıcı duraklatmadıysa sistem durdurmuştur; iş kuyruğa döner.
                    val now = dao.get(item.id)?.status
                    if (now == DownloadStatus.RUNNING || now == DownloadStatus.PROCESSING) dao.setStatus(item.id, interrupted())
                }
                throw e
            } catch (e: Exception) {
                val err = Errors.from(e)
                if (s.autoResume && err.kind in setOf(ErrorKind.NETWORK, ErrorKind.TIMEOUT) && !connectivity.online()) {
                    waiting += item.id
                    dao.setStatus(item.id, DownloadStatus.QUEUED)
                } else {
                    val message = Errors.userMessage(err)
                    dao.fail(item.id, message, err.kind.name)
                    settle(item.id) { it.copy(failed = it.failed + 1) }
                    events.failed(item, message)
                }
            } finally {
                lane.jobs.remove(item.id)
                _live.update { it - item.id }
                lane.signal.trySend(Unit)
            }
        }
        lane.jobs[item.id] = job
        job.start()
    }

    private suspend fun execute(item: DownloadEntity, s: NovaSettings) = supervisorScope {
        val dir = dirs.of(item.id)
        val meter = SpeedMeter()
        var latest = LiveProgress(item.doneBytes, item.totalBytes)
        fun show(p: LiveProgress) { latest = p; _live.update { it + (item.id to p) } }
        show(latest)
        val saver = launch {
            while (true) { delay(2000); latest.let { if (it.bytes == null && !it.ratio) dao.setProgress(item.id, it.done, it.total) } }
        }
        try {
            var files: List<File>
            var note: String? = null
            var name = item.fileName
            when (item.transport) {
                Transport.HTTP -> {
                    val target = File(dir, "dosya")
                    val meta = http.download(HttpJob(item.url, headersFrom(item.headers), target, s.connections, s.maxRetries, item.kind != MediaKind.FILE, item.kind == MediaKind.IMAGE)) { d, t ->
                        show(LiveProgress(d, t, meter.speed(d)))
                    }
                    if (name.isBlank()) name = meta.name.orEmpty().ifBlank { "dosya" }
                    name = withExtension(name, meta.mime, item.url)
                    files = listOf(target)
                    if (item.kind == MediaKind.VIDEO || item.kind == MediaKind.MOVIE) YtOptions.fromJson(item.options).let { o -> if (o.decorated) { show(latest.copy(processing = true, speed = 0)); decorate(item, o, files, name.substringAfterLast('.', "").lowercase(), dir) } }
                }
                Transport.YTDLP -> {
                    val share = if (s.speedLimit > 0) (s.speedLimit / lanes[0].jobs.size.coerceAtLeast(1)).coerceAtLeast(1024) else 0
                    val o = YtOptions.fromJson(item.options)
                    files = yt.download(item.url, headersFrom(item.headers), o, dir, s.connections, s.maxRetries, share, { note = it }) { d, t, p ->
                        show(LiveProgress(d, t, if (p) 0 else meter.speed(d), p))
                    }
                    name = "$name.${FileTypes.extOf(files[0].name)}"
                    if (name.endsWith(".mp3")) { show(latest.copy(processing = true, speed = 0)); tagger.tag(files[0], o.track, o.artist, o.cover, headersFrom(item.headers)) }
                    if (o.subtitles.isNotEmpty() && files.size == 1) note = listOfNotNull(note, "Altyazı alınamadı").joinToString(" · ")
                    if (!name.endsWith(".mp3") && o.decorated) { show(latest.copy(processing = true, speed = 0)); if (decorate(item, o, files, FileTypes.extOf(files[0].name), dir)) files = files.take(1) }
                }
                Transport.BUNDLE -> {
                    files = listOf(bundle.download(BundleTask.fromJson(item.options), dir, s.maxRetries) { d, t, b -> show(LiveProgress(d, t, meter.speed(b), bytes = b)) })
                    name = "$name.zip"
                }
                Transport.CONVERT -> {
                    val o = ConvertOptions.fromJson(item.options)
                    show(LiveProgress(0, 1000, ratio = true))
                    files = listOf(converter.convert(item.url, o, dir) { f -> show(LiveProgress((f * 1000).toLong(), 1000, ratio = true)) })
                    name = "$name.${files[0].extension}"
                    // Etiket yalnızca MP3'e yazılabilir; başka dosyayı bozar.
                    if (o.targetBytes == null && files[0].extension == "mp3") tagger.tag(files[0], item.title, null, item.thumbnail, headersFrom(item.headers))
                }
            }
            saver.cancel()
            dao.setStatus(item.id, DownloadStatus.PROCESSING)
            show(latest.copy(processing = true, speed = 0))
            finish(item, files, name, s, note)
            withContext(Dispatchers.IO) { dir.deleteRecursively() }
        } finally {
            saver.cancel()
            withContext(NonCancellable) {
                latest.let { if (it.bytes == null && !it.ratio && it.total != 0L) dao.setProgressIfActive(item.id, it) }
                // Dönüştürme kaldığı yerden sürmez; videonun geçici kopyası yer kaplamasın.
                if (item.transport == Transport.CONVERT) withContext(Dispatchers.IO) { dir.deleteRecursively() }
            }
        }
    }

    /** Kapağı, adı ve altyazıları dosyanın içine koyar. true: altyazılar içeride, ayrıca kaydedilmesi gerekmez. */
    private suspend fun decorate(item: DownloadEntity, o: YtOptions, files: List<File>, ext: String, dir: File): Boolean {
        val picture = File(dir, "kapak.jpg")
        val cover = o.cover?.takeIf { EmbedArgs.coverFits(ext) }?.let { u -> picture.takeIf { tagger.picture(u, headersFrom(item.headers), o.audio != null, it) } }
        return try { converter.embed(files[0], ext, Embed(o.track, o.artist, item.pageUrl.takeIf { o.track != null }, cover, if (o.embedSubtitles) files.drop(1) else emptyList())) } finally { picture.delete() }
    }

    private suspend fun finish(item: DownloadEntity, files: List<File>, name: String, s: NovaSettings, note: String?) {
        val kind = when {
            item.transport == Transport.BUNDLE -> MediaKind.GALLERY
            FileTypes.kindOf(FileTypes.extOf(name)) == MediaKind.AUDIO -> MediaKind.AUDIO
            else -> item.kind
        }
        val main = publisher.publish(files[0], name, kind, item.folder, s.folderFor(kind))
        val keep = settings.settings.first().keepHistory
        withContext(NonCancellable) {
            if (keep) dao.finish(item.id, main.name, main.uri, main.sha256, main.size, kind, System.currentTimeMillis()) else dao.delete(listOf(item.id))
            settle(item.id) { it.copy(done = it.done + 1, name = main.name) }
        }
        val stem = name.substringBeforeLast('.')
        for (sub in files.drop(1)) {
            // media.tr.srt -> Film.tr.srt; ana dosya hazır olduğundan altyazı hatası indirmeyi bozmaz.
            runCatching {
                val p = publisher.publish(sub, stem + sub.name.removePrefix("media"), kind, item.folder, s.folderFor(kind))
                if (keep) dao.insert(listOf(item.copy(
                    id = 0, title = p.name, fileName = p.name, kind = MediaKind.FILE, transport = Transport.HTTP, thumbnail = null, quality = null, options = "{}",
                    groupId = "sub:${item.id}", status = DownloadStatus.DONE, totalBytes = p.size, doneBytes = p.size, fileUri = p.uri, sha256 = p.sha256, finishedAt = System.currentTimeMillis()
                )))
            }.onFailure { if (it is CancellationException) throw it }
        }
        events.done(item.copy(fileName = main.name, fileUri = main.uri, totalBytes = main.size, kind = kind, status = DownloadStatus.DONE), note)
    }
}

private suspend fun DownloadDao.setProgressIfActive(id: Long, p: LiveProgress) {
    if (get(id)?.status?.let { it != DownloadStatus.DONE } == true) setProgress(id, p.done, p.total)
}

/** Son saniyelerin ortalamasıyla titremeyen hız ölçümü. */
class SpeedMeter(private val now: () -> Long = System::nanoTime) {
    private val samples = ArrayDeque<Pair<Long, Long>>()
    @Synchronized fun speed(done: Long): Long {
        val t = now()
        if (samples.isNotEmpty() && done < samples.last().second) samples.clear()
        samples.addLast(t to done)
        while (samples.size > 2 && t - samples.first().first > 3_000_000_000) samples.removeFirst()
        val (t0, d0) = samples.first()
        return if (t - t0 < 200_000_000) 0 else ((done - d0) * 1_000_000_000.0 / (t - t0)).toLong()
    }
}
