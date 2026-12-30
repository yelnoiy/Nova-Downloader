package com.nova.downloader

import android.content.Context
import com.nova.downloader.analyzer.AnalysisSession
import com.nova.downloader.analyzer.ImageProbe
import com.nova.downloader.core.AudioFormat
import com.nova.downloader.core.BulkQuality
import com.nova.downloader.core.Errors
import com.nova.downloader.core.ImageItem
import com.nova.downloader.core.MediaAnalysis
import com.nova.downloader.core.MediaKind
import com.nova.downloader.core.NovaSettings
import com.nova.downloader.core.Quality
import com.nova.downloader.core.SettingsRepository
import com.nova.downloader.database.DownloadEntity
import com.nova.downloader.engine.DownloadManager
import com.nova.downloader.engine.Requests
import com.nova.downloader.engine.VideoChoice
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * [media] ve [error] boşsa bağlantı henüz okunmadı. [send] doluysa indirilmesi istendi; okununca kendiliğinden kuyruğa girer.
 * [here]: dosyalarının kaçı kayıt klasöründe zaten var. [check]: onlar yeniden inmesin, yalnızca haber verilsin.
 */
data class BulkItem(val url: String, val media: MediaAnalysis? = null, val error: String? = null, val reading: Boolean = false, val send: BulkQuality? = null, val here: Int = 0, val check: Boolean = false)

/** Klasörde bulunduğu için inmeyen [count] dosya; [left] tanesi iniyor. */
data class Skipped(val url: String, val name: String, val count: Int, val left: Int)

/** Birden çok bağlantıyı birlikte okur ve hepsini tek seferde indirtir. İndirilmemiş bağlantılar uygulama kapansa da durur. */
@Singleton
class BulkList @Inject constructor(private val session: AnalysisSession, private val probe: ImageProbe, private val manager: DownloadManager, private val settings: SettingsRepository, @ApplicationContext context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val file = File(context.filesDir, "toplu.json")
    private val disk = Mutex()
    private val sending = Mutex()
    /** Siteler art arda gelen isteği kısıtladığı için aynı anda en çok iki bağlantı okunur. */
    private val gate = Semaphore(2)
    private val jobs = ConcurrentHashMap<String, Job>()
    private val _items = MutableStateFlow<List<BulkItem>>(emptyList())
    val items: StateFlow<List<BulkItem>> = _items
    private val skipped = MutableStateFlow<List<Skipped>>(emptyList())
    /** Klasörde olduğu için inmeyenler; bir kez okunur. */
    fun takeSkipped(): List<Skipped> = skipped.getAndUpdate { emptyList() }
    private val loaded = scope.launch(Dispatchers.IO) {
        val old = runCatching { JSONArray(file.readText()).let { a -> List(a.length()) { a.getJSONObject(it).let { o -> BulkItem(o.getString("u"), send = BulkQuality.entries.firstOrNull { q -> q.name == o.optString("q") }, check = o.optBoolean("c")) } } } }.getOrDefault(emptyList())
        _items.update { now -> (old + now).distinctBy { it.url }.take(LIMIT) }
    }

    /** Yeni eklenen bağlantı sayısı. Okuma [wake] ile, uygulama ekrandayken başlar. */
    suspend fun add(urls: List<String>): Int {
        loaded.join()
        var added = 0
        _items.update { now -> (now + urls.map { BulkItem(it) }).distinctBy { it.url }.take(LIMIT).also { added = it.size - now.size } }
        if (added > 0) save()
        return added
    }

    /** Bekleyen bağlantıları okumaya başlar. */
    fun wake() = _items.value.filter { it.media == null && it.error == null && !it.reading }.forEach { read(it.url) }

    fun retry(url: String) { change(url) { it.copy(error = null) }; wake() }

    fun remove(url: String) {
        _items.update { l -> l.filter { it.url != url } }
        jobs.remove(url)?.cancel()
        scope.launch { save() }
    }

    fun clear() = _items.value.forEach { remove(it.url) }

    /** Hazır olanları hemen, okunmakta olanları okundukça kuyruğa koyar. */
    fun download(quality: BulkQuality): Job {
        _items.update { l -> l.map { if (it.error == null) it.copy(send = quality, check = false) else it } }
        wake()
        return scope.launch { save(); flush() }
    }

    /** Bağlantıları doğrudan indirilmek üzere kaydeder; listede yer yoksa false. Okuma [finish] ile sürer. */
    suspend fun quick(urls: List<String>, quality: BulkQuality, check: Boolean = false): Boolean {
        loaded.join()
        _items.update { now -> (now + urls.map { BulkItem(it) }).distinctBy { it.url }.take(LIMIT).map { if (it.url in urls) it.copy(send = quality, error = null, check = check) else it } }
        save()
        return _items.value.map { it.url }.containsAll(urls)
    }

    /** İndirilmesi istenen bütün bağlantılar okunup kuyruğa girene kadar bekler; okunamayanları döndürür. */
    suspend fun finish(): List<BulkItem> {
        loaded.join()
        val asked = _items.value.filter { it.send != null && it.error == null }.map { it.url }.toMutableSet()
        flush()
        _items.first { l ->
            asked += l.filter { it.send != null && it.error == null }.map { it.url }
            l.filter { it.send != null && it.media == null && it.error == null && !it.reading }.forEach { read(it.url) }
            l.none { it.send != null && it.error == null }
        }
        return _items.value.filter { it.url in asked && it.error != null }
    }

    private fun change(url: String, f: (BulkItem) -> BulkItem) = _items.update { l -> l.map { if (it.url == url) f(it) else it } }

    private fun read(url: String) {
        change(url) { it.copy(reading = true) }
        val job = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            try {
                val media = look(url)
                val empty = if (count(media) == 0) EMPTY else null
                val here = if (empty == null) manager.twins(entities(media, BulkQuality.BEST, settings.settings.first())).count { it != null } else 0
                change(url) { it.copy(media = media.takeIf { empty == null }, error = empty, reading = false, here = here) }
                flush()
            } catch (e: CancellationException) { throw e } catch (e: Exception) {
                change(url) { it.copy(error = Errors.userMessage(Errors.from(e)), reading = false) }
            } finally { jobs.remove(url, coroutineContext[Job]!!) }
        }
        jobs.put(url, job)?.cancel()
        job.start()
    }

    /** Bağlantıyı listeye koymadan okur. */
    suspend fun look(url: String): MediaAnalysis = gate.withPermit { session.find(url).let { m -> pick(m, session.platforms.any { it.matches(url) && it.displayName == m.platform }) } }

    /**
     * Tanınan sitede gönderinin tamamı alınır. Diğer sayfalarda videonun yanındaki resimler sayfa süsü,
     * sonraki videolar çoğunlukla reklam ya da aynı videonun yedeğidir.
     */
    private suspend fun pick(m: MediaAnalysis, known: Boolean): MediaAnalysis {
        val videos = m.videos.filter { !it.live }
        return when {
            // Gönderiyi genel yöntem okuduysa resimler sayfanındır, gönderinin değil.
            known -> m.copy(videos = videos, images = if (m.loose) emptyList() else m.images)
            videos.isNotEmpty() -> m.copy(videos = videos.take(1), images = emptyList())
            m.file != null -> m
            else -> m.copy(videos = emptyList(), images = large(m))
        }
    }

    /** Simge ve düğme gibi küçük resimler inmesin diye boyutlara bakılır. */
    private suspend fun large(m: MediaAnalysis) = coroutineScope {
        val four = Semaphore(4)
        m.images.take(PER_PAGE).map { async { four.withPermit { probe.probe(it) } } }.awaitAll().filter { (it.width ?: 999) >= SMALL && (it.height ?: 999) >= SMALL }
    }

    private suspend fun flush() = sending.withLock {
        val ready = _items.value.filter { it.media != null && it.send != null }
        if (ready.isEmpty()) return@withLock
        val s = settings.settings.first()
        manager.enqueue(ready.flatMap { i ->
            val all = entities(i.media!!, i.send!!, s)
            if (!i.check) return@flatMap all
            val twins = manager.twins(all); val found = twins.filterNotNull()
            if (found.isNotEmpty()) skipped.update { it + Skipped(i.url, found[0].name, found.size, all.size - found.size) }
            all.filterIndexed { k, _ -> twins[k] == null }
        })
        val gone = ready.map { it.url }.toSet()
        _items.update { l -> l.filter { it.url !in gone } }
        save()
    }

    private suspend fun save() = disk.withLock {
        withContext(Dispatchers.IO) { runCatching { val t = File(file.path + ".yeni"); t.writeText(JSONArray(_items.value.map { JSONObject().put("u", it.url).put("q", it.send?.name).put("c", it.check) }).toString()); if (!t.renameTo(file)) { file.delete(); t.renameTo(file) } } }
    }

    companion object {
        const val LIMIT = 100
        const val EMPTY = "Burada indirilebilecek bir şey bulunamadı."
        private const val SMALL = 200
        private const val PER_PAGE = 200

        private val SIZE = Regex("[-_]\\d{2,4}x\\d{2,4}(?=\\.\\w+(?:\\?|$))|[?&](?:w|h|width|height|q|quality|resize|fit|size)=[^&]*")

        /** Sayfada tek bir asıl fotoğraf varsa yalnızca o: aynı resmin başka boyları ve yanındaki belirgin küçük resimler sayılmaz. */
        fun lead(m: MediaAnalysis): MediaAnalysis {
            if (!m.loose || m.images.size < 2) return m
            fun area(i: ImageItem) = i.width?.let { w -> i.height?.let { h -> w.toLong() * h } }
            val most = m.images.mapNotNull(::area).maxOrNull() ?: return m
            val main = m.images.filter { i -> area(i).let { it == null || it * 4 >= most } }.groupBy { SIZE.replace(it.url, "") }.values.map { g -> g.maxBy { area(it) ?: 0L } }
            return if (main.size == 1) m.copy(images = main) else m
        }

        fun count(m: MediaAnalysis) = m.images.size + m.videos.size + if (m.file != null) 1 else 0

        /** [images] ve [videos]: gönderiden istenenlerin sırası. */
        fun entities(m: MediaAnalysis, q: BulkQuality, s: NovaSettings, images: List<Int> = m.images.indices.toList(), videos: List<Int> = m.videos.indices.toList()): List<DownloadEntity> =
            Requests.images(m, images, s) + videos.map { m.videos[it] }.map { v ->
                Requests.video(m, (q == BulkQuality.AUDIO && v.hasAudioOnly || v.qualities.isEmpty()).let { sound -> VideoChoice(v, quality(v.qualities, if (q == BulkQuality.AUDIO) BulkQuality.BEST else q), audio = AudioFormat.MP3.takeIf { sound }, asMovie = !sound && m.kind == MediaKind.MOVIE) }, s)
            } + listOfNotNull(m.file?.let { Requests.file(m, it) })

        /** İstenen boyu aşmayan en iyi kalite; hepsi aşıyorsa en küçüğü. */
        fun quality(all: List<Quality>, q: BulkQuality): Quality? = all.filter { it.height <= q.height }.maxByOrNull { it.height } ?: all.minByOrNull { it.height }
    }
}
