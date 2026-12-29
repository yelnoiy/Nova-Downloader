package com.nova.downloader

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.nova.downloader.adapters.Playlist
import com.nova.downloader.adapters.PlaylistItem
import com.nova.downloader.adapters.PlaylistReader
import com.nova.downloader.adapters.VideoSiteAdapter
import com.nova.downloader.core.*
import com.nova.downloader.database.DownloadEntity
import com.nova.downloader.engine.DownloadManager
import com.nova.downloader.engine.Requests
import com.nova.downloader.engine.VideoChoice
import com.nova.downloader.ui.*
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject

data class PlaylistState(val list: Playlist? = null, val error: String? = null)

@HiltViewModel
class PlaylistViewModel @Inject constructor(private val reader: PlaylistReader, private val manager: DownloadManager, private val settings: SettingsRepository) : ViewModel() {
    val state = MutableStateFlow(PlaylistState())
    private var id: String? = null
    private var job: Job? = null
    fun open(list: String, again: Boolean = false) {
        if (list == id && !again) return
        id = list; job?.cancel(); state.value = PlaylistState()
        job = viewModelScope.launch {
            state.value = try { PlaylistState(reader.read(list)) } catch (e: CancellationException) { throw e } catch (e: Exception) { PlaylistState(error = Errors.userMessage(Errors.from(e))) }
        }
    }
    /** Kayıt klasöründe zaten duran videoların listedeki sırası. */
    suspend fun twins(items: List<PlaylistItem>, q: BulkQuality): List<Int> = manager.twins(playlistEntities(items, q, false, settings.settings.first())).let { t -> items.indices.filter { t[it] != null }.map { items[it].index } }
    fun download(picked: List<PlaylistItem>, q: BulkQuality, numbered: Boolean, done: () -> Unit) = viewModelScope.launch {
        manager.enqueue(playlistEntities(picked, q, numbered, settings.settings.first())); done()
    }
}

/** Her video kendi adresiyle kuyruğa girer; liste sonradan değişse de seçilen video iner. */
fun playlistEntities(picked: List<PlaylistItem>, q: BulkQuality, numbered: Boolean, s: NovaSettings): List<DownloadEntity> {
    val digits = (picked.maxOfOrNull { it.index } ?: 0).toString().length.coerceAtLeast(2)
    return picked.map { i ->
        val m = VideoSiteAdapter.early(i.url, i.title, "YouTube", i.author, i.thumbnail, false)
        val source = m.videos[0]
        val e = Requests.video(m, VideoChoice(source, source.qualities.firstOrNull { it.height == q.height } ?: source.qualities[0], audio = AudioFormat.MP3.takeIf { q == BulkQuality.AUDIO }), s)
        if (numbered) e.copy(fileName = Names.sanitize("${"%0${digits}d".format(i.index)} - ${e.fileName}")) else e
    }
}

@Composable
fun PlaylistRoute(id: String, onBack: () -> Unit, onQueued: () -> Unit, vm: PlaylistViewModel = hiltViewModel()) {
    LaunchedEffect(id) { vm.open(id) }
    val state by vm.state.collectAsStateWithLifecycle()
    PlaylistScreen(state, onBack, { vm.open(id, true) }, vm::twins) { p, q, n -> vm.download(p, q, n, onQueued) }
}

@Composable
fun PlaylistScreen(state: PlaylistState, onBack: () -> Unit, onRetry: () -> Unit, onTwins: suspend (List<PlaylistItem>, BulkQuality) -> List<Int> = { _, _ -> emptyList() }, onDownload: (List<PlaylistItem>, BulkQuality, Boolean) -> Unit) {
    state.list?.let { PlaylistPicker(it, onBack, onTwins, onDownload); return }
    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), Arrangement.spacedBy(16.dp)) {
        ScreenHeader("Liste", onBack = onBack)
        if (state.error != null) Notice(state.error) { GhostButton("Yeniden dene", onRetry, icon = NovaIcons.Refresh) }
        else Row(Modifier.fillMaxWidth().padding(vertical = 40.dp), Arrangement.spacedBy(14.dp, Alignment.CenterHorizontally), Alignment.CenterVertically) {
            CircularProgressIndicator(Modifier.size(24.dp), nova.accentText, 3.dp); Text("Listedeki videolar okunuyor", style = MaterialTheme.typography.bodyLarge, color = nova.text)
        }
    }
}

@Composable
private fun PlaylistPicker(list: Playlist, onBack: () -> Unit, onTwins: suspend (List<PlaylistItem>, BulkQuality) -> List<Int>, onDownload: (List<PlaylistItem>, BulkQuality, Boolean) -> Unit) {
    val open = remember(list) { list.items.filter { it.blocked == null } }
    var off by rememberSaveable(list.title) { mutableStateOf(emptyList<Int>()) }
    var quality by rememberSaveable { mutableStateOf(BulkQuality.BEST) }
    var numbered by rememberSaveable { mutableStateOf(true) }
    val sound = quality == BulkQuality.AUDIO
    // Klasörde olanlar bir kez seçimden çıkarılır; kullanıcının sonradan seçtiğine karışılmaz. Video ile ses ayrı dosyadır.
    var here by rememberSaveable(list.title) { mutableStateOf(emptyList<Int>()) }
    var looked by rememberSaveable(list.title) { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(list, sound) {
        if (looked == sound) return@LaunchedEffect
        val found = onTwins(open, quality)
        off = off - here.toSet() + found; here = found; looked = sound
    }
    val dropped = remember(off) { off.toSet() }
    val picked = open.filter { it.index !in dropped }
    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp + LocalBottomSpace.current), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item { ScreenHeader("Listeden seç", onBack = onBack) }
            item {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(list.title, style = MaterialTheme.typography.titleLarge, color = nova.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(listOfNotNull(list.author, "${list.total} video").joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = nova.muted)
                    if (list.total > list.items.size) Text("Listenin ilk ${list.items.size} videosu gösteriliyor.", style = MaterialTheme.typography.bodySmall, color = nova.warn)
                }
            }
            item { Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) { BulkQuality.entries.forEach { q -> Pill(q.label, q == quality, { quality = q }) } } }
            item { SwitchRow("Adın başına sıra numarası koy", "Dosyalar klasörde liste sırasıyla dizilir.", numbered) { numbered = it } }
            if (here.isNotEmpty()) item { Notice("${here.size} ${if (sound) "ses" else "video"} klasöründe zaten var. Onları seçmeden bıraktım; istersen yine seçebilirsin.", color = nova.warn, icon = NovaIcons.Folder) }
            item { GhostButton(if (picked.isEmpty()) "Tümünü seç" else "Seçimi kaldır", { off = if (picked.isEmpty()) emptyList() else open.map { it.index } }, icon = if (picked.isEmpty()) NovaIcons.Check else NovaIcons.Close) }
            items(list.items, key = { it.index }) { i -> ItemRow(i, i.blocked == null && i.index !in dropped, i.index in here) { on -> off = if (on) off - i.index else off + i.index } }
        }
        Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().bottomFade().padding(bottom = LocalBottomSpace.current).padding(horizontal = 16.dp, vertical = 10.dp)) {
            PrimaryButton(if (picked.isEmpty()) "Video seç" else if (quality == BulkQuality.AUDIO) "${picked.size} sesi indir" else "${picked.size} videoyu indir", { onDownload(picked, quality, numbered) }, Modifier.fillMaxWidth(), NovaIcons.Download, picked.isNotEmpty())
        }
    }
}

@Composable
private fun ItemRow(i: PlaylistItem, on: Boolean, here: Boolean, onChange: (Boolean) -> Unit) = Row(
    Modifier.fillMaxWidth().alpha(if (i.blocked == null) 1f else .5f).clip(ControlShape).toggleable(on, i.blocked == null, Role.Checkbox, onChange).padding(vertical = 6.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically
) {
    CheckDot(on)
    Thumb(i.thumbnail, MediaKind.VIDEO, Modifier.size(84.dp, 52.dp))
    Column(Modifier.weight(1f)) {
        Text("${i.index}. ${i.title}", style = MaterialTheme.typography.titleSmall, color = nova.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
        (i.blocked ?: listOfNotNull(i.durationSec?.let(Format::duration), "Klasörde var".takeIf { here }).joinToString(" · ").ifEmpty { null })?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = if (here) nova.warn else nova.muted) }
    }
}
