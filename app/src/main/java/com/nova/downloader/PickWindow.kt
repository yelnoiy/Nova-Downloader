package com.nova.downloader

import android.content.Context
import android.os.SystemClock
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.hilt.work.HiltWorker
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.CoroutineWorker
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.nova.downloader.core.*
import com.nova.downloader.engine.DownloadManager
import com.nova.downloader.engine.Notices
import com.nova.downloader.ui.*
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/** [media] boşsa bağlantıya hâlâ bakılıyordur. [done]: iş bitti, bu sözle kapanılır. */
data class PickState(val media: List<MediaAnalysis> = emptyList(), val done: Word? = null)

/** Penceredeki tek kutu: [post] sıralı gönderinin [at] sıralı fotoğrafı ya da videosu. */
data class PickTile(val post: Int, val at: Int, val video: Boolean)

fun tiles(media: List<MediaAnalysis>): List<PickTile> = media.flatMapIndexed { p, m -> m.images.indices.map { PickTile(p, it, false) } + m.videos.indices.map { PickTile(p, it, true) } }

/** Bu sitelerde seçilecek fotoğraf olmaz; bağlantı pencere açılmadan iner. */
private val videoOnly = arrayOf("youtube.com", "youtu.be", "vimeo.com", "dailymotion.com", "dai.ly", "twitch.tv")
internal fun mayHavePhotos(urls: List<String>) = urls.any { !Urls.hostIs(it, *videoOnly) || YoutubePosts.id(it) != null }

/** Kısayolla gelen bağlantıları okur. Sonuç burada durduğu için pencere kapansa da okuma sürer, bildirime dokununca baştan başlamaz. */
@Singleton
class PickDesk @Inject constructor(private val bulk: BulkList, private val manager: DownloadManager, private val repo: SettingsRepository, private val notices: Notices, @ApplicationContext private val context: Context) {
    /** [unread]: okunamayan bağlantılar ve nedenleri. */
    class Found(val media: List<MediaAnalysis>, val unread: List<Pair<String, String>>)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val jobs = ConcurrentHashMap<List<String>, Pair<Long, Deferred<Found>>>()

    fun look(links: List<String>): Deferred<Found> = jobs.compute(links) { _, old ->
        // Sitelerin verdiği dosya adresleri bir süre sonra geçersiz kalır.
        old?.takeIf { SystemClock.elapsedRealtime() - it.first < FRESH_MS } ?: (SystemClock.elapsedRealtime() to scope.async { read(links) })
    }!!.second

    fun drop(links: List<String>) { jobs.remove(links) }

    private suspend fun read(links: List<String>): Found = coroutineScope {
        val all = links.map { u -> async { try { bulk.look(u).let { m -> if (BulkList.count(m) > 0) BulkList.lead(m) to null else null to BulkList.EMPTY } } catch (e: CancellationException) { throw e } catch (e: Exception) { null to Errors.userMessage(Errors.from(e)) } } }.awaitAll()
        Found(all.mapNotNull { it.first }, links.zip(all).filter { it.second.first == null }.map { (u, r) -> u to r.second!! })
    }

    /** Sorulacak bir şey yoksa işi bitirip söylenecek sözü, birden çok fotoğraf varsa null döndürür. */
    suspend fun settle(links: List<String>, f: Found): Word? = when {
        f.media.isEmpty() -> fail(links, f)
        f.media.sumOf { it.images.size } > 1 -> null
        else -> enqueue(links, f, tiles(f.media), true)
    }

    /** Okunamayan bağlantı pencere açmaz: nedeni bildirilir, bağlantı Toplu link listesinde durur. */
    private suspend fun fail(links: List<String>, f: Found): Word {
        val told = NotificationManagerCompat.from(context).areNotificationsEnabled()
        drop(links); bulk.add(links)
        if (told) f.unread.forEach { (u, why) -> notices.unread(u, why) }
        return Word("İndirilemedi: ${f.unread[0].second}", !told)
    }

    /** Fotoğraf seçtirmeyen dosya bağlantıları ve okunamayanlar seçimle birlikte yola çıkar; okunamayan, hatasıyla Toplu link listesinde kalır. */
    suspend fun enqueue(links: List<String>, f: Found, picked: List<PickTile>, all: Boolean): Word {
        drop(links)
        val s = repo.settings.first()
        val wanted = f.media.flatMapIndexed { p, m -> picked.filter { it.post == p }.let { t -> BulkList.entities(m, s.quickQuality, s, t.filter { !it.video }.map { it.at }, t.filter { it.video }.map { it.at }) } }
        val here = manager.twins(wanted).count { it != null }
        manager.enqueue(wanted)
        if (f.unread.isNotEmpty()) bulk.quickly(context, f.unread.map { it.first }, s.quickQuality)
        return Word("Zembil indiriyor: " + (if (all) s.quickQuality.label else counts(picked)) + if (here > 0) " (${if (here == wanted.size) "klasöründe zaten vardı" else "$here tanesi klasöründe zaten vardı"})" else "")
    }

    private companion object { const val FRESH_MS = 30 * 60_000L }
}

/** Pencere beklenmeden bırakılan okumayı uygulama ekranda değilken bitirir. Seçilecek fotoğraf varsa bildirimle sorar. */
@HiltWorker
class PickWorker @AssistedInject constructor(@Assisted context: Context, @Assisted params: WorkerParameters, private val desk: PickDesk, private val notices: Notices, private val repo: SettingsRepository) : CoroutineWorker(context, params) {
    override suspend fun getForegroundInfo() = notices.reading()

    override suspend fun doWork(): Result {
        val links = inputData.getStringArray(LINKS)?.toList() ?: return Result.failure()
        runCatching { setForeground(getForegroundInfo()) }
        val found = desk.look(links).await()
        val word = desk.settle(links, found)
        if (word == null) notices.choose(links, found.media.sumOf { it.images.size }, found.media.sumOf { it.videos.size })
        else if (word.problem || repo.settings.first().popups) withContext(Dispatchers.Main) { Toast.makeText(applicationContext, word.text, Toast.LENGTH_LONG).show() }
        return Result.success()
    }

    companion object {
        private const val LINKS = "baglantilar"
        /** WorkManager en çok 10 KB veri taşır. */
        fun fits(links: List<String>) = links.sumOf { it.length + 4 } < 8_000
        fun start(c: Context, links: List<String>) {
            WorkManager.getInstance(c).enqueue(OneTimeWorkRequestBuilder<PickWorker>().setInputData(workDataOf(LINKS to links.toTypedArray())).setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST).build())
        }
    }
}

/** Kısayolun seçim penceresi. Birden çok fotoğraf çıkarsa onaylanmadan kuyruğa bir şey girmez. */
@HiltViewModel
class PickViewModel @Inject constructor(private val desk: PickDesk, private val bulk: BulkList, private val repo: SettingsRepository, @ApplicationContext private val context: Context) : ViewModel() {
    val state = MutableStateFlow<PickState?>(null)
    val settings = repo.settings.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    private var urls = emptyList<String>()
    private var found: PickDesk.Found? = null
    private var job: Job? = null
    /** Okuma bitti, karar veriliyor ya da kuyruğa konuyor; artık ikinci kez istenmez. */
    private var sending = false

    fun open(links: List<String>) {
        urls = links; job?.cancel(); state.value = PickState()
        job = viewModelScope.launch {
            val f = desk.look(links).await(); sending = true
            val word = desk.settle(links, f)
            found = f; sending = false
            state.value = if (word == null) PickState(f.media) else PickState(done = word)
        }
    }

    private val waiting get() = !sending && state.value.let { it != null && it.done == null && it.media.isEmpty() }

    /** Telefonu hemen bırakır; okuma arkada sürer, seçim gerekirse bildirimle sorulur. */
    fun later() {
        if (!waiting) return
        // Bildirim kapalıyken sonradan sorulamaz; bağlantı yine de kaybolmasın.
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled() || !PickWorker.fits(urls)) return all()
        job?.cancel(); PickWorker.start(context, urls); state.value = PickState(done = Word(""))
    }

    /** Bakılmasını beklemeden, ayar kapalıymış gibi indirir. */
    fun all() {
        if (!waiting) return
        job?.cancel(); desk.drop(urls); sending = true
        job = viewModelScope.launch { state.value = PickState(done = bulk.quickly(context, urls, repo.settings.first().quickQuality)) }
    }

    fun cancel() { job?.cancel(); desk.drop(urls) }

    fun send(picked: List<PickTile>) {
        val f = found ?: return
        if (sending) return
        sending = true
        job = viewModelScope.launch { state.value = PickState(done = desk.enqueue(urls, f, picked, false)) }
    }
}

private fun counts(t: List<PickTile>) = listOf(t.count { !it.video } to "fotoğraf", t.count { it.video } to "video").filter { it.first > 0 }.joinToString(", ") { "${it.first} ${it.second}" }

/** Bağlantı okunurken altta duran küçük kutu. Kutunun dışına dokunulduğu an telefon bırakılır; ekran donmuş gibi kalmaz. */
@Composable
fun ReadingCard(onLeave: () -> Unit, onAll: () -> Unit, onCancel: () -> Unit) = Box(Modifier.fillMaxSize(), Alignment.BottomCenter) {
    Box(Modifier.matchParentSize().pointerInput(Unit) { awaitEachGesture { awaitFirstDown(); onLeave() } })
    Column(Modifier.safeDrawingPadding().padding(12.dp).widthIn(max = 480.dp).fillMaxWidth().clip(CardShape).background(nova.surface).then(if (LocalGlass.current) Modifier.glassRim(CardShape, if (nova.dark) .22f else .95f, .05f) else Modifier)
        .pointerInput(Unit) { detectTapGestures { } }.padding(16.dp), Arrangement.spacedBy(12.dp)) {
        Text("Bağlantıya bakılıyor", style = MaterialTheme.typography.titleMedium, color = nova.text)
        NovaProgress(null)
        Text("Beklemek istemezsen ekrana dokun, arkada sürer. Seçilecek fotoğraf çıkarsa bildirim gelir.", style = MaterialTheme.typography.bodyMedium, color = nova.muted)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { GhostButton("Vazgeç", onCancel); GhostButton("Sormadan indir", onAll, Modifier.weight(1f)) }
    }
}

/** Bulunulan uygulamanın üstünde, ekranın altında açılan küçük pencere. */
@Composable
fun PickWindow(media: List<MediaAnalysis>, onClose: () -> Unit, onSend: (List<PickTile>) -> Unit) {
    val shown = remember { MutableTransitionState(false).apply { targetState = true } }
    Box(Modifier.fillMaxSize(), Alignment.BottomCenter) {
        AnimatedVisibility(shown, Modifier.matchParentSize(), enter = fadeIn()) { Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .55f)).clickable(null, null, onClickLabel = "Kapat", onClick = onClose)) }
        AnimatedVisibility(shown, Modifier.safeDrawingPadding().padding(12.dp), enter = fadeIn() + slideInVertically { it / 3 }) {
            Column(Modifier.widthIn(max = 480.dp).fillMaxWidth().heightIn(max = 580.dp).clip(CardShape).background(nova.surface).then(if (LocalGlass.current) Modifier.glassRim(CardShape, if (nova.dark) .22f else .95f, .05f) else Modifier)
                .pointerInput(Unit) { detectTapGestures { } }.padding(16.dp), Arrangement.spacedBy(12.dp)) {
                Picker(media, onClose, onSend)
            }
        }
    }
}

@Composable
private fun ColumnScope.Picker(media: List<MediaAnalysis>, onClose: () -> Unit, onSend: (List<PickTile>) -> Unit) {
    val all = remember(media) { tiles(media) }
    var picked by rememberSaveable(media.map { it.pageUrl }) { mutableStateOf(emptyList<Int>()) }
    val whole = picked.size == all.size
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Hangileri insin?", style = MaterialTheme.typography.titleLarge, color = nova.text)
            Text("${counts(all)} · ${media.singleOrNull()?.title ?: "${media.size} bağlantı"}", style = MaterialTheme.typography.bodySmall, color = nova.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Pill(if (whole) "Seçimi kaldır" else "Tümünü seç", whole, { picked = if (whole) emptyList() else all.indices.toList() })
    }
    LazyVerticalGrid(GridCells.Fixed(3), Modifier.weight(1f, false).clip(ControlShape), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        itemsIndexed(all) { i, t -> TileBox(media[t.post], t, i in picked) { on -> picked = if (on) picked + i else picked - i } }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        GhostButton("Vazgeç", onClose, Modifier.heightIn(min = 56.dp))
        val chosen = picked.sorted().map { all[it] }
        PrimaryButton(if (chosen.isEmpty()) "Fotoğraf seç" else "İndir: ${counts(chosen)}", { onSend(chosen) }, Modifier.weight(1f), enabled = chosen.isNotEmpty())
    }
}

@Composable
private fun TileBox(m: MediaAnalysis, t: PickTile, on: Boolean, onChange: (Boolean) -> Unit) = Box(
    Modifier.fillMaxWidth().aspectRatio(1f).clip(ControlShape).then(if (on) Modifier.border(4.dp, nova.accent, ControlShape) else Modifier)
        .toggleable(on, role = Role.Checkbox, onValueChange = onChange).semantics { contentDescription = "${if (t.video) "Video" else "Fotoğraf"} ${t.at + 1}" }
) {
    if (t.video) Thumb(m.videos[t.at].thumbnail, MediaKind.VIDEO, Modifier.matchParentSize()) else m.images[t.at].let { Thumb(it.thumbUrl, MediaKind.IMAGE, Modifier.matchParentSize(), it.headers) }
    Box(Modifier.align(Alignment.TopEnd).padding(7.dp)) { CheckDot(on) }
}
