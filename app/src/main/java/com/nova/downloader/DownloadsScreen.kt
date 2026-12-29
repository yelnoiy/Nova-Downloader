package com.nova.downloader

import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.layout.Box
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.background
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.nova.downloader.core.*
import com.nova.downloader.database.DownloadDao
import com.nova.downloader.database.DownloadEntity
import com.nova.downloader.database.DownloadStatus
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import com.nova.downloader.engine.ConvertOptions
import com.nova.downloader.engine.DownloadManager
import com.nova.downloader.engine.Requests
import com.nova.downloader.engine.YtOptions
import com.nova.downloader.engine.LiveProgress
import com.nova.downloader.engine.headersFrom
import com.nova.downloader.settings.Confirm
import com.nova.downloader.ui.*
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.text.Collator
import java.util.Date
import java.util.Locale
import javax.inject.Inject

@HiltViewModel
class DownloadsViewModel @Inject constructor(private val manager: DownloadManager, private val dao: DownloadDao, repo: SettingsRepository, private val vault: Vault) : ViewModel() {
    val folder = repo.settings.map { it.folderUri }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), "")
    val active = dao.observeActive().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    val done = dao.observeDone().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    val live = manager.live
    fun act(a: Action, d: DownloadEntity) { viewModelScope.launch { when (a) {
        Action.PAUSE -> manager.pause(d.id); Action.RESUME -> manager.resume(d.id); Action.CANCEL -> manager.cancel(d.id); Action.FIRST -> manager.prioritize(d.id)
        Action.FAVORITE -> dao.setFavorite(d.id, !d.favorite); Action.DELETE -> manager.deleteFinished(listOf(d) + dao.group("sub:${d.id}"), true); Action.FORGET -> manager.deleteFinished(listOf(d), false); Action.LOCK -> vault.lock(listOf(d))
    } } }
    fun convert(d: DownloadEntity, o: ConvertOptions) { viewModelScope.launch { manager.enqueue(listOf(Requests.convert(d, o))) } }
    fun pauseAll() { viewModelScope.launch { manager.pauseAll() } }
    fun resumeAll() { viewModelScope.launch { manager.resumeAll() } }
}

enum class Action { PAUSE, RESUME, CANCEL, FIRST, FAVORITE, DELETE, FORGET, LOCK }
enum class LibrarySort(val label: String) { NEW("En yeni"), OLD("En eski"), NAME("Ada göre"), SIZE("Boyuta göre") }
enum class LibraryFilter(val label: String, val kinds: Set<MediaKind>) {
    ALL("Tümü", MediaKind.entries.toSet()), MOVIES("Filmler", setOf(MediaKind.MOVIE)), VIDEOS("Videolar", setOf(MediaKind.VIDEO)),
    IMAGES("Görseller", setOf(MediaKind.IMAGE, MediaKind.GALLERY)), AUDIO("Sesler", setOf(MediaKind.AUDIO)), OTHER("Diğer", setOf(MediaKind.FILE)), FAVORITES("Favoriler", MediaKind.entries.toSet())
}

fun library(all: List<DownloadEntity>, query: String, filter: LibraryFilter, sort: LibrarySort): List<DownloadEntity> {
    val tr = Locale("tr"); val q = query.trim().lowercase(tr)
    val collator = Collator.getInstance(tr)
    return all.filter { it.kind in filter.kinds && (filter != LibraryFilter.FAVORITES || it.favorite) && (q.isEmpty() || listOf(it.fileName, it.title, it.platform, it.folder).any { f -> q in f.lowercase(tr) }) }.let { l ->
        when (sort) {
            LibrarySort.NEW -> l.sortedByDescending { it.finishedAt }; LibrarySort.OLD -> l.sortedBy { it.finishedAt }
            LibrarySort.NAME -> l.sortedWith { a, b -> collator.compare(a.fileName, b.fileName) }; LibrarySort.SIZE -> l.sortedByDescending { it.totalBytes }
        }
    }
}

fun DownloadEntity.thumbModel(): Any? = if (status == DownloadStatus.DONE && kind == MediaKind.IMAGE && fileUri != null) Uri.parse(fileUri) else thumbnail
fun DownloadEntity.imageHeaders(): Map<String, String> = runCatching { headersFrom(headers) }.getOrDefault(emptyMap()).filterKeys { it == "Referer" }

private fun DownloadEntity.clipped() = transport == Transport.YTDLP && runCatching { YtOptions.fromJson(options).clipped }.getOrDefault(false)

fun statusText(d: DownloadEntity, live: LiveProgress?): String = when (d.status) {
    DownloadStatus.QUEUED -> "Sırada"; DownloadStatus.PAUSED -> "Duraklatıldı"; DownloadStatus.PROCESSING -> "Kaydediliyor"
    DownloadStatus.RUNNING -> if (d.transport == Transport.CONVERT) "Dönüştürülüyor" else if (live?.processing == true) "Birleştiriliyor" else if (live == null || live.done == 0L) { if (d.clipped()) "Bölüm alınıyor" else "Hazırlanıyor" } else "İndiriliyor"; DownloadStatus.FAILED -> d.error ?: "İndirilemedi"; DownloadStatus.DONE -> "Tamamlandı"
}

/** Medyayı uygulama içinde, diğer dosyaları uygun uygulamada açar. */
fun openDownload(c: Context, d: DownloadEntity, all: List<DownloadEntity>, onPlay: (PlayerRequest) -> Unit, onView: (ViewerRequest) -> Unit) {
    val uri = d.fileUri ?: return
    when (d.kind) {
        MediaKind.VIDEO, MediaKind.MOVIE, MediaKind.AUDIO -> onPlay(PlayerRequest(uri, d.title, subtitles = all.filter { it.groupId == "sub:${d.id}" }.mapNotNull { s -> s.fileUri?.let { it to s.fileName } }))
        MediaKind.IMAGE -> { val l = all.filter { it.kind == MediaKind.IMAGE && it.fileUri != null }; onView(ViewerRequest(l.map { ViewItem(it.fileUri!!, it.fileUri!!, emptyMap()) }, l.indexOfFirst { it.id == d.id }.coerceAtLeast(0))) }
        else -> launch(c, Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(uri), FileTypes.mimeOf(d.fileName)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Bu dosyayı açacak bir uygulama yok.")
    }
}

private fun launch(c: Context, i: Intent, missing: String) = try { c.startActivity(i) } catch (e: ActivityNotFoundException) { Toast.makeText(c, missing, Toast.LENGTH_LONG).show() } catch (e: SecurityException) { Toast.makeText(c, missing, Toast.LENGTH_LONG).show() }

private fun share(c: Context, d: DownloadEntity) = launch(c, Intent.createChooser(Intent(Intent.ACTION_SEND).setType(FileTypes.mimeOf(d.fileName)).putExtra(Intent.EXTRA_STREAM, Uri.parse(d.fileUri)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), d.fileName), "Paylaşılamadı.")

/** Dosya kullanıcının seçtiği bir klasördeyse o klasörün adresi. */
internal fun chosenFolder(uri: String?): Uri? = uri?.takeIf { it.isNotEmpty() }?.let(Uri::parse)?.takeIf { it.authority != android.provider.MediaStore.AUTHORITY && it.pathSegments.firstOrNull() == "tree" }
    ?.let { DocumentsContract.buildDocumentUri(it.authority, DocumentsContract.getTreeDocumentId(it)) }

private fun openFolder(c: Context, chosen: Uri?) {
    val folder = Intent(Intent.ACTION_VIEW).setDataAndType(chosen ?: DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:Download/${com.nova.downloader.core.Brand.FOLDER}"), DocumentsContract.Document.MIME_TYPE_DIR)
    try { c.startActivity(folder) } catch (e: Exception) { launch(c, Intent(android.app.DownloadManager.ACTION_VIEW_DOWNLOADS), "Dosya yöneticisi bulunamadı.") }
}

@Composable
fun DownloadsRoute(onVault: () -> Unit, onPlay: (PlayerRequest) -> Unit, onView: (ViewerRequest) -> Unit, onEdit: (DownloadEntity) -> Unit = {}, vm: DownloadsViewModel = hiltViewModel()) {
    val active by vm.active.collectAsStateWithLifecycle()
    val done by vm.done.collectAsStateWithLifecycle()
    val live by vm.live.collectAsStateWithLifecycle()
    val folder by vm.folder.collectAsStateWithLifecycle()
    val c = LocalContext.current
    val a = active ?: return; val d = done ?: return
    DownloadsScreen(a, d, live, vm::act, vm::pauseAll, vm::resumeAll, { openDownload(c, it, d, onPlay, onView) }, { share(c, it) }, { d -> openFolder(c, chosenFolder(if (d != null) d.fileUri else folder)) }, onVault = onVault, canLock = { Identity.ready(c).also { if (!it) Toast.makeText(c, Identity.MISSING, Toast.LENGTH_LONG).show() } }, onConvert = vm::convert, onEdit = onEdit)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadsScreen(
    active: List<DownloadEntity>, done: List<DownloadEntity>, live: Map<Long, LiveProgress>, onAct: (Action, DownloadEntity) -> Unit, onPauseAll: () -> Unit, onResumeAll: () -> Unit,
    onOpen: (DownloadEntity) -> Unit, onShare: (DownloadEntity) -> Unit, onFolder: (DownloadEntity?) -> Unit, startTab: Int = if (active.isEmpty() && done.isNotEmpty()) 1 else 0, onVault: () -> Unit = {}, canLock: () -> Boolean = { true }, onConvert: (DownloadEntity, ConvertOptions) -> Unit = { _, _ -> }, onEdit: (DownloadEntity) -> Unit = {}
) {
    var tab by rememberSaveable { mutableIntStateOf(startTab) }
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf(LibraryFilter.ALL) }
    var sort by rememberSaveable { mutableStateOf(LibrarySort.NEW) }
    var folders by rememberSaveable { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var sheet by remember { mutableStateOf<DownloadEntity?>(null) }
    var deleting by remember { mutableStateOf<DownloadEntity?>(null) }
    var converting by remember { mutableStateOf<DownloadEntity?>(null) }
    val pick = rememberConvertPicker { d, o -> tab = 0; onConvert(d, o) }
    var locking by remember { mutableStateOf<DownloadEntity?>(null) }
    val shown = remember(done, query, filter, sort) { library(done, query, filter, sort) }
    LazyVerticalGrid(GridCells.Adaptive(150.dp), Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 16.dp + LocalBottomSpace.current), verticalArrangement = Arrangement.spacedBy(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        full { ScreenHeader("İndirmeler", Modifier.padding(start = 6.dp)) { IconBtn(NovaIcons.Lock, "Kilitli klasör", onVault); IconBtn(NovaIcons.Folder, "İndirme klasörünü aç", { onFolder(null) }) } }
        full { Segments(listOf(if (active.isEmpty()) "Yolda" else "Yolda (${active.size})", "Kitaplık"), tab, { tab = it }) }
        if (tab == 0) {
            if (active.isEmpty()) full { EmptyState(NovaIcons.Basket, "Zembil boş", "Ana sayfaya bir bağlantı yapıştır; indirdiklerin yoldayken burada görünür.") }
            else {
                if (active.any { it.transport != Transport.CONVERT || it.status == DownloadStatus.PAUSED }) full {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(Format.speed(live.values.sumOf { it.speed }), Modifier.weight(1f).padding(start = 6.dp), style = MaterialTheme.typography.titleLarge, color = nova.text, maxLines = 1)
                        if (active.any { it.status == DownloadStatus.PAUSED }) GhostButton("Sürdür", onResumeAll, icon = NovaIcons.Play)
                        if (active.any { it.transport != Transport.CONVERT && it.status in setOf(DownloadStatus.RUNNING, DownloadStatus.QUEUED) }) GhostButton("Duraklat", onPauseAll, icon = NovaIcons.Pause)
                    }
                }
                items(active, key = { it.id }, span = { GridItemSpan(maxLineSpan) }) { ActiveCard(it, live[it.id], { a -> onAct(a, it) }, Modifier.animateItem()) }
            }
        } else {
            full {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { SearchField(query) { query = it } }
                    Box {
                        IconBtn(NovaIcons.Sort, "Sırala: ${sort.label}", { menu = true })
                        DropdownMenu(menu, { menu = false }, containerColor = nova.raised) {
                            LibrarySort.entries.forEach { s -> DropdownMenuItem({ Text(s.label, color = if (s == sort) nova.accentText else nova.text) }, { sort = s; menu = false }) }
                            DropdownMenuItem({ Text(if (folders) "Düz liste" else "Klasörlere ayır", color = nova.text) }, { folders = !folders; menu = false })
                        }
                    }
                }
            }
            full { Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) { LibraryFilter.entries.forEach { f -> Pill(f.label, f == filter, { filter = f }) } } }
            full { GhostButton("Telefondaki videoyu dönüştür", pick, Modifier.fillMaxWidth(), NovaIcons.Refresh) }
            if (shown.isEmpty()) full { EmptyState(NovaIcons.Folder, if (done.isEmpty()) "Kitaplık boş" else "Eşleşen dosya yok", if (done.isEmpty()) "Geçmiş açıkken biten indirmeler burada toplanır." else "Aramayı veya filtreyi değiştir.") }
            else if (folders) shown.groupBy { it.folder.ifEmpty { "Klasörsüz" } }.toSortedMap().forEach { (f, l) ->
                full("k$f") { SectionTitle(f) { Text("${l.size}", style = MaterialTheme.typography.bodyMedium, color = nova.muted) } }
                items(l, key = { it.id }) { DoneCard(it, { onOpen(it) }, { sheet = it }, Modifier.animateItem()) }
            } else items(shown, key = { it.id }) { DoneCard(it, { onOpen(it) }, { sheet = it }, Modifier.animateItem()) }
        }
    }
    sheet?.let { d ->
        ModalBottomSheet({ sheet = null }, containerColor = nova.surface) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(d.fileName, style = MaterialTheme.typography.titleMedium, color = nova.text)
                listOf("Boyut" to Format.bytes(d.totalBytes), "Kaynak" to d.platform, "Kalite" to d.quality.orEmpty(), "Klasör" to (chosenFolder(d.fileUri)?.let { Uri.decode(it.lastPathSegment.orEmpty()).substringAfter(':') } ?: d.folder), "Tarih" to d.finishedAt?.let { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, Locale("tr")).format(Date(it)) }.orEmpty(), "SHA-256" to d.sha256.orEmpty())
                    .filter { it.second.isNotBlank() }.forEach { (k, v) -> Row { Text(k, Modifier.width(84.dp), style = MaterialTheme.typography.bodyMedium, color = nova.muted); Text(v, style = MaterialTheme.typography.bodyMedium, color = nova.text) } }
                Spacer(Modifier.height(4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GhostButton("Aç", { sheet = null; onOpen(d) }, Modifier.weight(1f), NovaIcons.Play); GhostButton("Paylaş", { sheet = null; onShare(d) }, Modifier.weight(1f), NovaIcons.Share)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (d.editable) GhostButton("Düzenle", { sheet = null; onEdit(d) }, Modifier.weight(1f), NovaIcons.Cut)
                    GhostButton(if (d.favorite) "Favoriden çıkar" else "Favorilere ekle", { sheet = null; onAct(Action.FAVORITE, d) }, Modifier.weight(1f), if (d.favorite) NovaIcons.StarFill else NovaIcons.Star)
                }
                if (d.convertible) GhostButton(if (d.kind == MediaKind.AUDIO) "MP3'e çevir" else "Sese çevir ya da küçült", { sheet = null; converting = d }, Modifier.fillMaxWidth(), NovaIcons.Refresh)
                GhostButton("Kilitli klasöre taşı", { sheet = null; if (canLock()) locking = d }, Modifier.fillMaxWidth(), NovaIcons.Lock)
                GhostButton("Konumunu aç", { sheet = null; onFolder(d) }, Modifier.fillMaxWidth(), NovaIcons.Folder)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GhostButton("Listeden kaldır", { sheet = null; onAct(Action.FORGET, d) }, Modifier.weight(1f), NovaIcons.Close); GhostButton("Dosyayı sil", { sheet = null; deleting = d }, Modifier.weight(1f), NovaIcons.Trash, danger = true)
                }
            }
        }
    }
    converting?.let { d -> ConvertSheet(d, { converting = null }) { o -> converting = null; tab = 0; onConvert(d, o) } }
    locking?.let { d -> Confirm("Kilitli klasöre taşınsın mı?", "Dosya galeriden ve kitaplıktan çıkar; yalnızca parmak izin ya da ekran kilidinle açılır. $VAULT_WARNING", "Kilitle", { locking = null }) { locking = null; onAct(Action.LOCK, d) } }
    deleting?.let { d -> Confirm("Dosya silinsin mi?", "\"${d.fileName}\" telefondan kalıcı olarak silinir.", "Dosyayı sil", { deleting = null }) { deleting = null; onAct(Action.DELETE, d) } }
}

private val DownloadEntity.convertible get() = fileUri != null && (kind == MediaKind.VIDEO || kind == MediaKind.MOVIE || kind == MediaKind.AUDIO && FileTypes.extOf(fileName) != "mp3")

private val DownloadEntity.editable get() = fileUri != null && kind in setOf(MediaKind.VIDEO, MediaKind.MOVIE, MediaKind.AUDIO)

/** Dosya seçiciden gelen, kitaplıkta olmayan dosya. */
internal fun pickedFile(c: Context, u: Uri): DownloadEntity {
    runCatching { c.contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
    val (name, size) = runCatching { c.contentResolver.query(u, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME, android.provider.OpenableColumns.SIZE), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) to it.getLong(1) else null } }.getOrNull() ?: ("Dosya" to 0L)
    val audio = c.contentResolver.getType(u)?.startsWith("audio") ?: (FileTypes.kindOf(FileTypes.extOf(name)) == MediaKind.AUDIO)
    return DownloadEntity(0, "", "", name.substringBeforeLast('.'), name, kind = if (audio) MediaKind.AUDIO else MediaKind.VIDEO, transport = Transport.CONVERT, platform = "Telefon", totalBytes = size, fileUri = u.toString())
}

/** Yalnızca dosyadan gerçekten küçük olan boyutlar sunulur. */
internal fun shrinkSizes(bytes: Long) = listOf(16L, 25, 50, 100, 250, 500).map { it shl 20 }.filter { it < bytes * 9 / 10 }

/** Telefondan dosya seçtirir, ardından dönüştürme seçeneklerini açar. */
@Composable
internal fun rememberConvertPicker(onConvert: (DownloadEntity, ConvertOptions) -> Unit): () -> Unit {
    val context = LocalContext.current
    var file by remember { mutableStateOf<DownloadEntity?>(null) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u -> u?.let { file = pickedFile(context, it) } }
    file?.let { d -> ConvertSheet(d, { file = null }) { o -> file = null; onConvert(d, o) } }
    return { pick.launch(arrayOf("video/*", "audio/*")) }
}

/** Telefondan dosya seçtirip düzenleme ekranını açar. */
@Composable
internal fun rememberEditPicker(onEdit: (DownloadEntity) -> Unit): () -> Unit {
    val context = LocalContext.current
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u -> u?.let { onEdit(pickedFile(context, it)) } }
    return { pick.launch(arrayOf("video/*", "audio/*")) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ConvertSheet(d: DownloadEntity, onClose: () -> Unit, onPick: (ConvertOptions) -> Unit) = ModalBottomSheet(onClose, containerColor = nova.surface) { ConvertPanel(d, onPick) }

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ConvertPanel(d: DownloadEntity, onPick: (ConvertOptions) -> Unit) = Column(Modifier.verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
    Text(d.fileName, style = MaterialTheme.typography.titleMedium, color = nova.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
    Text("Asıl dosya yerinde kalır, yanına yenisi eklenir.", style = MaterialTheme.typography.bodyMedium, color = nova.muted)
    if (d.kind == MediaKind.AUDIO && FileTypes.extOf(d.fileName) == "mp3") Text("Bu dosya zaten MP3.", style = MaterialTheme.typography.bodyMedium, color = nova.text)
    else GhostButton("MP3 yap", { onPick(ConvertOptions()) }, Modifier.fillMaxWidth(), NovaIcons.Music)
    if (d.kind != MediaKind.AUDIO) {
        val sizes = shrinkSizes(d.totalBytes)
        SectionTitle("Küçült")
        if (sizes.isEmpty()) Text("Bu video zaten küçük.", style = MaterialTheme.typography.bodyMedium, color = nova.muted)
        else {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { sizes.forEach { s -> GhostButton("En çok ${s shr 20} MB", { onPick(ConvertOptions(s)) }) } }
            Text("Görüntü kalitesi boyuta göre düşer. Uzun videolarda zaman alır ve telefon ısınabilir.", style = MaterialTheme.typography.bodySmall, color = nova.muted)
        }
    }
}

private fun LazyGridScope.full(key: Any? = null, content: @Composable LazyGridItemScope.() -> Unit) = item(key, { GridItemSpan(maxLineSpan) }, content = content)

@Composable
private fun SearchField(value: String, onChange: (String) -> Unit) = androidx.compose.material3.OutlinedTextField(
    value, onChange, Modifier.fillMaxWidth(), singleLine = true, shape = CircleShape, colors = androidx.compose.material3.OutlinedTextFieldDefaults.colors(unfocusedContainerColor = nova.surface, focusedContainerColor = nova.surface, unfocusedBorderColor = nova.surface), placeholder = { Text("Kitaplıkta ara", color = nova.muted) },
    leadingIcon = { androidx.compose.material3.Icon(NovaIcons.Search, null, Modifier.size(20.dp), nova.muted) }, trailingIcon = if (value.isEmpty()) null else ({ IconBtn(NovaIcons.Close, "Aramayı temizle", { onChange("") }, tint = nova.muted) })
)

@Composable
private fun ActiveCard(d: DownloadEntity, live: LiveProgress?, onAct: (Action) -> Unit, modifier: Modifier) = Panel(modifier.fillMaxWidth(), padding = 14.dp) {
    val running = d.status == DownloadStatus.RUNNING || d.status == DownloadStatus.PROCESSING
    val p = live ?: LiveProgress(d.doneBytes, d.totalBytes)
    var info = ""
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Thumb(d.thumbModel(), d.kind, Modifier.size(58.dp), d.imageHeaders())
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(d.fileName.ifBlank { d.title }, style = MaterialTheme.typography.titleSmall, color = nova.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) { d.quality?.let { Tag(it, color = nova.accentText) }; if (d.platform.isNotEmpty()) Tag(d.platform) }
        }
        p.fraction?.let { Text("%${(it * 100).toInt()}", style = MaterialTheme.typography.titleLarge, color = if (running) nova.accentText else nova.muted) }
    }
    Spacer(Modifier.height(10.dp))
    if (d.status == DownloadStatus.FAILED) Text(d.error ?: "İndirilemedi", style = MaterialTheme.typography.bodySmall, color = nova.error)
    else {
        NovaProgress(if (running && (p.processing || p.done == 0L)) null else p.fraction ?: if (running) null else 0f, color = if (running) null else nova.muted)
        val amount = if (p.bytes != null) "${p.done}/${p.total} görsel · ${Format.bytes(p.bytes!!)}" else if (p.ratio) null else if (p.total > 0) "${Format.bytes(p.done)} / ${Format.bytes(p.total)}" else if (p.done > 0) Format.bytes(p.done) else null
        val rate = if (running && !p.processing && p.speed > 0) Format.speed(p.speed) else statusText(d, live)
        info = listOfNotNull(amount, rate, if (running) p.etaSec?.let { "${Format.eta(it)} kaldı" } else null).joinToString(" · ")
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(info, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = nova.muted, maxLines = 2)
        if (d.status == DownloadStatus.QUEUED) IconBtn(NovaIcons.Up, "Öne al", { onAct(Action.FIRST) })
        when (d.status) {
            // Dönüştürme kaldığı yerden sürmez; yalnızca iptal edilir.
            DownloadStatus.RUNNING, DownloadStatus.QUEUED -> if (d.transport != Transport.CONVERT) IconBtn(NovaIcons.Pause, "Duraklat", { onAct(Action.PAUSE) })
            DownloadStatus.PAUSED -> IconBtn(NovaIcons.Play, "Sürdür", { onAct(Action.RESUME) }, tint = nova.accentText)
            DownloadStatus.FAILED -> IconBtn(NovaIcons.Refresh, "Yeniden dene", { onAct(Action.RESUME) }, tint = nova.accentText)
            else -> Unit
        }
        IconBtn(NovaIcons.Trash, "İptal et ve yarım dosyayı sil", { onAct(Action.CANCEL) }, tint = nova.muted)
    }
}

@Composable
private fun DoneCard(d: DownloadEntity, onOpen: () -> Unit, onMore: () -> Unit, modifier: Modifier) =
    FileCard(d.fileName, d.kind, listOfNotNull(Format.bytes(d.totalBytes), d.quality).joinToString(" · "), d.thumbModel(), d.imageHeaders(), d.favorite, onOpen, onMore, modifier)

/** Kapağı büyük gösteren kitaplık kartı. */
@Composable
fun FileCard(name: String, kind: MediaKind, detail: String, picture: Any?, headers: Map<String, String>, favorite: Boolean, onOpen: () -> Unit, onMore: () -> Unit, modifier: Modifier) = Column(modifier.fillMaxWidth().glassCard(CardShape).clickable(role = Role.Button, onClick = onOpen)) {
    Box {
        Thumb(picture, kind, Modifier.fillMaxWidth().aspectRatio(1.3f), headers)
        Text(kind.label(), Modifier.align(Alignment.BottomStart).padding(9.dp).clip(CircleShape).background(Ink.copy(alpha = .78f)).padding(horizontal = 10.dp, vertical = 4.dp), style = MaterialTheme.typography.labelSmall, color = Cream)
        if (favorite) Box(Modifier.align(Alignment.TopEnd).padding(9.dp).size(30.dp).clip(CircleShape).background(Ink.copy(alpha = .78f)), Alignment.Center) { androidx.compose.material3.Icon(NovaIcons.StarFill, "Favori", Modifier.size(16.dp), nova.image) }
    }
    Row(Modifier.padding(start = 14.dp, top = 6.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.titleSmall, color = nova.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = nova.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        IconBtn(NovaIcons.More, "Seçenekler", onMore, tint = nova.muted)
    }
}
