package com.nova.downloader

import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nova.downloader.core.*
import com.nova.downloader.engine.DownloadManager
import com.nova.downloader.ui.*
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/** [media] ve [error] boşsa bağlantıya hâlâ bakılıyordur. [done]: indirme başladı, pencere bu sözle kapanır. */
data class PickState(val media: List<MediaAnalysis> = emptyList(), val error: String? = null, val done: String? = null)

/** Penceredeki tek kutu: [post] sıralı gönderinin [at] sıralı fotoğrafı ya da videosu. */
data class PickTile(val post: Int, val at: Int, val video: Boolean)

fun tiles(media: List<MediaAnalysis>): List<PickTile> = media.flatMapIndexed { p, m -> m.images.indices.map { PickTile(p, it, false) } + m.videos.indices.map { PickTile(p, it, true) } }

/** Bu sitelerde seçilecek fotoğraf olmaz; bağlantı pencere açılmadan iner. */
private val videoOnly = arrayOf("youtube.com", "youtu.be", "vimeo.com", "dailymotion.com", "dai.ly", "twitch.tv")
internal fun mayHavePhotos(urls: List<String>) = urls.any { !Urls.hostIs(it, *videoOnly) }

/** Kısayolun seçim penceresi. Bağlantı burada, pencere açıkken okunur; onaylanmadan listeye ve kuyruğa bir şey girmez. */
@HiltViewModel
class PickViewModel @Inject constructor(private val bulk: BulkList, private val manager: DownloadManager, private val repo: SettingsRepository, @ApplicationContext private val context: Context) : ViewModel() {
    val state = MutableStateFlow<PickState?>(null)
    val settings = repo.settings.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    private var urls = emptyList<String>()
    private var unread = emptyList<String>()
    private var job: Job? = null

    fun open(links: List<String>) {
        urls = links; job?.cancel(); state.value = PickState()
        job = viewModelScope.launch {
            val all = coroutineScope { links.map { u -> async { try { bulk.look(u).let { m -> if (BulkList.count(m) > 0) m to null else null to BulkList.EMPTY } } catch (e: CancellationException) { throw e } catch (e: Exception) { null to Errors.userMessage(Errors.from(e)) } } }.awaitAll() }
            val media = all.mapNotNull { it.first }
            unread = links.filterIndexed { i, _ -> all[i].first == null }
            if (media.isEmpty()) state.value = PickState(error = all.firstNotNullOf { it.second })
            else if (media.sumOf { it.images.size } > 1) state.value = PickState(media)
            else enqueue(media, tiles(media), true)
        }
    }

    fun retry() = open(urls)

    /** Bakılmasını beklemeden, ayar kapalıymış gibi indirir. */
    fun skip() {
        job?.cancel()
        job = viewModelScope.launch { state.value = PickState(done = bulk.quickly(context, urls, repo.settings.first().quickQuality)) }
    }

    fun send(picked: List<PickTile>) {
        val media = state.value?.media.orEmpty()
        if (media.isEmpty() || job?.isActive == true) return
        job = viewModelScope.launch { enqueue(media, picked, false) }
    }

    /** Fotoğraf seçtirmeyen dosya bağlantıları ve okunamayanlar seçimle birlikte yola çıkar; okunamayan, hatasıyla Toplu link listesinde kalır. */
    private suspend fun enqueue(media: List<MediaAnalysis>, picked: List<PickTile>, all: Boolean) {
        val s = repo.settings.first()
        val wanted = media.flatMapIndexed { p, m -> picked.filter { it.post == p }.let { t -> BulkList.entities(m, s.quickQuality, s, t.filter { !it.video }.map { it.at }, t.filter { it.video }.map { it.at }) } }
        val here = manager.twins(wanted).count { it != null }
        manager.enqueue(wanted)
        if (unread.isNotEmpty()) bulk.quickly(context, unread, s.quickQuality)
        state.value = PickState(done = "Zembil indiriyor: " + (if (all) s.quickQuality.label else counts(picked)) + if (here > 0) " (${if (here == wanted.size) "klasöründe zaten vardı" else "$here tanesi klasöründe zaten vardı"})" else "")
    }
}

private fun counts(t: List<PickTile>) = listOf(t.count { !it.video } to "fotoğraf", t.count { it.video } to "video").filter { it.first > 0 }.joinToString(", ") { "${it.first} ${it.second}" }

/** Bulunulan uygulamanın üstünde, ekranın altında açılan küçük pencere. */
@Composable
fun PickWindow(state: PickState, onClose: () -> Unit, onSkip: () -> Unit, onRetry: () -> Unit, onSend: (List<PickTile>) -> Unit) {
    val shown = remember { MutableTransitionState(false).apply { targetState = true } }
    Box(Modifier.fillMaxSize(), Alignment.BottomCenter) {
        AnimatedVisibility(shown, Modifier.matchParentSize(), enter = fadeIn()) { Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .55f)).clickable(null, null, onClickLabel = "Kapat", onClick = onClose)) }
        AnimatedVisibility(shown, Modifier.safeDrawingPadding().padding(12.dp), enter = fadeIn() + slideInVertically { it / 3 }) {
            Column(Modifier.widthIn(max = 480.dp).fillMaxWidth().heightIn(max = 580.dp).clip(CardShape).background(nova.surface).then(if (LocalGlass.current) Modifier.glassRim(CardShape, if (nova.dark) .22f else .95f, .05f) else Modifier)
                .pointerInput(Unit) { detectTapGestures { } }.padding(16.dp), Arrangement.spacedBy(12.dp)) {
                if (state.media.isNotEmpty()) Picker(state.media, onClose, onSend)
                else if (state.error != null) {
                    Notice(state.error)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { GhostButton("Kapat", onClose, Modifier.weight(1f)); GhostButton("Yeniden dene", onRetry, Modifier.weight(1f), NovaIcons.Refresh) }
                } else {
                    Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), Arrangement.spacedBy(14.dp, Alignment.CenterHorizontally), Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(24.dp), nova.accentText, 3.dp); Text("Bağlantıya bakılıyor", style = MaterialTheme.typography.bodyLarge, color = nova.text)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { GhostButton("Vazgeç", onClose); GhostButton("Beklemeden indir", onSkip, Modifier.weight(1f), NovaIcons.Download) }
                }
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
