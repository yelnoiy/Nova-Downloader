package com.nova.downloader.settings

import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.shape.CircleShape
import com.nova.downloader.core.Brand
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import com.nova.downloader.ui.IconBtn
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.material3.Icon
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.border
import android.os.StatFs
import android.os.Environment
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.background
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.nova.downloader.core.*
import com.nova.downloader.database.DownloadDao
import com.nova.downloader.engine.DownloadManager
import com.nova.downloader.engine.YtDlp
import com.nova.downloader.ui.*
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

data class Storage(val total: Long, val free: Long)

fun readStorage(): Storage = runCatching { StatFs(Environment.getExternalStorageDirectory().path).let { Storage(it.totalBytes, it.availableBytes) } }.getOrDefault(Storage(0, 0))

@HiltViewModel
class SettingsViewModel @Inject constructor(
    @ApplicationContext private val context: Context, private val repo: SettingsRepository, private val updates: UpdateCenter, val config: UpdateConfig,
    private val dao: DownloadDao, private val manager: DownloadManager, private val yt: YtDlp, private val sessions: SessionStore
) : ViewModel() {
    val settings: StateFlow<NovaSettings?> = repo.settings.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    val update = updates.state
    val updatesEnabled get() = updates.enabled
    val message = MutableStateFlow<String?>(null)
    val engine = MutableStateFlow("")
    val engineBusy = MutableStateFlow(false)

    init { viewModelScope.launch { engine.value = runCatching { yt.version() }.getOrNull() ?: "kurulamadı" } }

    fun set(f: (NovaSettings) -> NovaSettings) { viewModelScope.launch { repo.update(f) } }
    fun folder(uri: Uri?, images: Boolean) {
        if (uri == null) return
        runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
            .onSuccess {
                val label = Uri.decode(uri.lastPathSegment.orEmpty()).substringAfter(':').ifEmpty { "Seçilen klasör" }
                set { s -> if (images) s.copy(imageFolderUri = uri.toString(), imageFolderLabel = label) else s.copy(folderUri = uri.toString(), folderLabel = label) }
            }
            .onFailure { message.value = "Bu klasöre erişim izni alınamadı." }
    }
    fun clearHistory() { viewModelScope.launch { dao.clearHistory(); message.value = "İndirme geçmişi temizlendi. Dosyalar silinmedi." } }
    fun clean() { viewModelScope.launch { val n = manager.cleanLeftovers(); message.value = if (n > 0) "${Format.bytes(n)} yer açıldı." else "Temizlenecek yarım dosya yok." } }
    fun signOut() { sessions.clear(); message.value = "Tarayıcı oturumları kapatıldı." }
    fun checkUpdate() = updates.check(false)
    fun download() = updates.download()
    fun installIntent(f: java.io.File) = updates.installIntent(f)
    fun updateEngine() {
        viewModelScope.launch {
            engineBusy.value = true
            message.value = try { if (yt.update()) "Medya altyapısı güncellendi." else "Medya altyapısı zaten güncel." } catch (e: java.io.IOException) { Errors.userMessage(Errors.from(e)) }
            engine.value = runCatching { yt.version() }.getOrNull() ?: engine.value
            engineBusy.value = false
        }
    }
}

@Composable
fun SettingsRoute(onTile: (android.content.Context) -> Unit, onWidget: (android.content.Context) -> Unit, vm: SettingsViewModel = hiltViewModel()) {
    val s by vm.settings.collectAsStateWithLifecycle()
    val update by vm.update.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    val engine by vm.engine.collectAsStateWithLifecycle()
    val busy by vm.engineBusy.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { vm.folder(it, false) }
    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { vm.folder(it, true) }
    s?.let {
        SettingsScreen(it, vm::set, readStorage(), { picker.launch(null) }, vm::clearHistory, vm::clean, vm::signOut, vm.config.versionName, vm.updatesEnabled, update, vm::checkUpdate, vm::download,
            { f -> context.startActivity(vm.installIntent(f)) }, engine, busy, vm::updateEngine, message, { vm.message.value = null }, { imagePicker.launch(null) }, { onTile(context) }, { onWidget(context) })
    }
}

@Composable
fun SettingsScreen(
    s: NovaSettings, set: ((NovaSettings) -> NovaSettings) -> Unit, storage: Storage, onFolder: () -> Unit, onClearHistory: () -> Unit, onClean: () -> Unit, onSignOut: () -> Unit,
    version: String, updatesEnabled: Boolean, update: UpdateState, onCheck: () -> Unit, onDownload: () -> Unit, onInstall: (java.io.File) -> Unit,
    engine: String, engineBusy: Boolean, onEngine: () -> Unit, message: String?, onMessageSeen: () -> Unit, onImageFolder: () -> Unit = {}, onTile: () -> Unit = {}, onWidget: () -> Unit = {}
) {
    var ask by rememberSaveable { mutableStateOf<String?>(null) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 16.dp + com.nova.downloader.ui.LocalBottomSpace.current), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item { ScreenHeader("Ayarlar", Modifier.padding(start = 6.dp)) }
        if (message != null) item { Notice(message, color = nova.accentText, icon = NovaIcons.Info) { GhostButton("Tamam", onMessageSeen) } }
        item { UpdatePanel(version, updatesEnabled, update, onCheck, onDownload, onInstall, s.autoUpdate) { v -> set { it.copy(autoUpdate = v) } } }
        item {
            Group("İndirme", NovaIcons.Download, nova.file) {
                Stepper("Aynı anda indirme", s.maxConcurrent, 1..10) { v -> set { it.copy(maxConcurrent = v) } }
                Stepper("Dosya başına bağlantı", s.connections, 1..16) { v -> set { it.copy(connections = v) } }
                Stepper("Hatada yeniden deneme", s.maxRetries, 0..20) { v -> set { it.copy(maxRetries = v) } }
                Label("Hız sınırı", if (s.speedLimit == 0L) "Sınırsız" else Format.speed(s.speedLimit))
                Choices(listOf(0L to "Sınırsız", 512L shl 10 to "512 KB/sn", 1L shl 20 to "1 MB/sn", 3L shl 20 to "3 MB/sn", 10L shl 20 to "10 MB/sn"), s.speedLimit) { v -> set { it.copy(speedLimit = v) } }
                SwitchRow("Yalnızca Wi-Fi", "Mobil veride indirmeler bekler.", s.network == NetworkPolicy.WIFI_ONLY) { v -> set { it.copy(network = if (v) NetworkPolicy.WIFI_ONLY else NetworkPolicy.ANY) } }
                SwitchRow("Otomatik devam ettir", "Ağ gelince ya da uygulama açılınca kaldığı yerden sürer.", s.autoResume) { v -> set { it.copy(autoResume = v) } }
                Label("Sormadan inecek kalite", null)
                Choices(com.nova.downloader.core.BulkQuality.entries.map { it to it.label }, s.quickQuality) { v -> set { it.copy(quickQuality = v) } }
                Text("Paylaş menüsündeki \"Zembil ile hemen indir\", bildirim paneli düğmesi ve widget bu kaliteyi indirir.", style = MaterialTheme.typography.bodySmall, color = nova.muted)
                Label("Videoyla inecek altyazı", null)
                Choices(com.nova.downloader.core.SubtitleLang.entries.map { it to it.label }, s.subtitle) { v -> set { it.copy(subtitle = v) } }
                Text("Videoda bu dil varsa altyazı dosyası da iner. Kendi altyazısı yoksa sitenin otomatik altyazısı alınır.", style = MaterialTheme.typography.bodySmall, color = nova.muted)
                SwitchRow("Bitince bildir", null, s.notifyDone) { v -> set { it.copy(notifyDone = v) } }
                SwitchRow("Alttaki kısa yazılar", "Kısayollarla indirirken çıkan \"Zembil indiriyor\" gibi yazılar. Kapatırsan yalnızca bir sorun olunca çıkar.", s.popups) { v -> set { it.copy(popups = v) } }
                SwitchRow("İndirme çubuğu", "Uygulamanın altında açılan iniyor ve indirildi çubuğu. Kapatırsan indirmeleri Kitaplık'tan izlersin.", s.trayBar) { v -> set { it.copy(trayBar = v) } }
            }
        }
        item {
            Group("Videoya eklenenler", NovaIcons.Skip, nova.video) {
                Text("Buradaki seçimler video ekranında da değişir; toplu ve hemen indirmede de geçerlidir.", style = MaterialTheme.typography.bodyMedium, color = nova.muted)
                SponsorCard(s.extras) { v -> set { it.copy(extras = v) } }
                Text("Yalnızca YouTube videolarında çalışır.", style = MaterialTheme.typography.bodySmall, color = nova.muted)
                EmbedCard(s.extras) { v -> set { it.copy(extras = v) } }
                Text("MP3'ün içine kapak, parça ve sanatçı adı her zaman yazılır.", style = MaterialTheme.typography.bodySmall, color = nova.muted)
            }
        }
        item {
            Group("Kısayollar", NovaIcons.Paste, nova.audio) {
                Text("Bağlantıyı kopyala, düğmeye bas: Zembil açılmadan, yukarıda seçtiğin kaliteyle iner.", style = MaterialTheme.typography.bodyMedium, color = nova.muted)
                SwitchRow("Fotoğrafları seçerek indir", "Bağlantıda birden fazla fotoğraf varsa küçük bir pencere açılır; istediklerini seçip onaylarsın. Tek fotoğraf ve video sormadan iner.", s.pickPhotos) { v -> set { it.copy(pickPhotos = v) } }
                GhostButton("Bildirim paneline ekle", onTile, Modifier.fillMaxWidth(), NovaIcons.Download)
                Text("Kendiliğinden eklenmezse: denetim merkezini aç, düzenle simgesine bas. Uygulama geçişleri bölümünde Zembil ile indir'in artısına dokun.", style = MaterialTheme.typography.bodySmall, color = nova.muted)
                GhostButton("Ana ekrana widget ekle", onWidget, Modifier.fillMaxWidth(), NovaIcons.Home)
                Text("Kendiliğinden eklenmezse: ana ekranda boş bir yere basılı tut, Widget'lar bölümünden Zembil'i seç.", style = MaterialTheme.typography.bodySmall, color = nova.muted)
            }
        }
        item {
            Group("Klasör ve dosya adı", NovaIcons.Folder, nova.image) {
                Label("İndirme klasörü", if (s.folderUri.isEmpty()) "İndirilenler/${Brand.FOLDER}" else s.folderLabel)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GhostButton("Klasör seç", onFolder, icon = NovaIcons.Folder)
                    if (s.folderUri.isNotEmpty()) GhostButton("Varsayılana dön", { set { it.copy(folderUri = "", folderLabel = "") } })
                }
                Label("Görsel klasörü", if (s.imageFolderUri.isEmpty()) "İndirme klasörüyle aynı" else s.imageFolderLabel)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GhostButton("Görsel klasörü seç", onImageFolder, icon = NovaIcons.Image)
                    if (s.imageFolderUri.isNotEmpty()) GhostButton("Kaldır", { set { it.copy(imageFolderUri = "", imageFolderLabel = "") } })
                }
                Text("Seçtiğin klasöre dosyalar doğrudan konur, içinde alt klasör açılmaz.", style = MaterialTheme.typography.bodySmall, color = nova.muted)
                SwitchRow("Kilitli klasörde kategoriler", "Fotoğraflar, videolar ve sesler ayrı ayrı gösterilebilir. Kapatırsan hepsi tek listede durur.", s.vaultGroups) { v -> set { it.copy(vaultGroups = v) } }
                SwitchRow("Klasörde varsa haber ver", "İndirmeden önce seçtiğin klasöre bakılır, geçmişe değil. Dosyayı sildiysen ya da adını değiştirdiysen uyarı çıkmaz.", s.warnTwin) { v -> set { it.copy(warnTwin = v) } }
                Template("Video adı", s.videoTemplate) { v -> set { it.copy(videoTemplate = v) } }
                Template("Görsel adı", s.imageTemplate) { v -> set { it.copy(imageTemplate = v) } }
                Text("Kullanılabilenler: ${Names.placeholders.joinToString(" ")}", style = MaterialTheme.typography.bodySmall, color = nova.muted)
            }
        }
        item {
            Group("Görünüm ve gizlilik", NovaIcons.Star, nova.audio) {
                Label("Tema", null)
                Choices(listOf(ThemeMode.DARK to "Koyu", ThemeMode.LIGHT to "Açık", ThemeMode.SYSTEM to "Sistem"), s.theme) { v -> set { it.copy(theme = v) } }
                Label("Renk", s.accent.label)
                AccentChoices(s.accent) { v -> set { it.copy(accent = v) } }
                SwitchRow("Cam efekti", "Çubuklar arkalarındaki içeriği bükerek gösterir. Telefon yavaşlarsa ya da yazılar zor okunursa kapat.", s.glass) { v -> set { it.copy(glass = v) } }
                SwitchRow("İndirme geçmişini tut", "Kapatırsan yeni inenler Kitaplığa ve ana sayfaya eklenmez. Dosyalar telefonda kalır.", s.keepHistory) { v -> set { it.copy(keepHistory = v) } }
                SwitchRow("Panodaki bağlantıyı öner", "Uygulama açıkken kopyaladığın bağlantı ana ekranda önerilir.", s.clipboardWatch) { v -> set { it.copy(clipboardWatch = v) } }
                Label("Tarayıcıda arama", null)
                Choices(com.nova.downloader.core.SearchEngine.entries.map { it to it.label }, s.search) { v -> set { it.copy(search = v) } }
                SwitchRow("Tarayıcı oturumumu kullan", "Dahili tarayıcıda giriş yaptığın sitelerden indirirken o oturum kullanılır. YouTube hariçtir.", s.useSessions) { v -> set { it.copy(useSessions = v) } }
                GhostButton("Tarayıcı oturumlarını kapat", { ask = "oturum" }, icon = NovaIcons.Trash)
            }
        }
        item {
            Group("Depolama", NovaIcons.File, nova.video) {
                if (storage.total > 0) { NovaProgress((storage.total - storage.free).toFloat() / storage.total); Text("${Format.bytes(storage.free)} boş, toplam ${Format.bytes(storage.total)}", style = MaterialTheme.typography.bodySmall, color = nova.muted) }
                GhostButton("Yarım kalan dosyaları temizle", onClean, icon = NovaIcons.Refresh)
                GhostButton("İndirme geçmişini temizle", { ask = "gecmis" }, icon = NovaIcons.Trash, danger = true)
            }
        }
        item {
            Group("Medya altyapısı", NovaIcons.Settings, nova.image) {
                Label("yt-dlp", engine.ifEmpty { "Okunuyor" })
                Text("Siteler değiştikçe video indirme bozulabilir. Önce bunu güncellemeyi dene.", style = MaterialTheme.typography.bodySmall, color = nova.muted)
                GhostButton(if (engineBusy) "Güncelleniyor" else "Altyapıyı güncelle", onEngine, icon = NovaIcons.Refresh, enabled = !engineBusy)
            }
        }
        item {
            Text("${Brand.NAME} $version, GPL-3.0 lisansıyla sunulur; yt-dlp, FFmpeg ve youtubedl-android kullanır. DRM korumalı içerikleri indirmez. Yalnızca indirme hakkın olan içerikler için kullan.",
                Modifier.padding(bottom = 12.dp), style = MaterialTheme.typography.bodySmall, color = nova.muted)
        }
    }
    ask?.let { what ->
        Confirm(if (what == "gecmis") "Geçmiş temizlensin mi?" else "Oturumlar kapatılsın mı?",
            if (what == "gecmis") "Kitaplıktaki kayıtlar silinir. İndirdiğin dosyalar telefonda kalır." else "Dahili tarayıcıda giriş yaptığın bütün siteler için yeniden giriş yapman gerekir.",
            if (what == "gecmis") "Geçmişi temizle" else "Oturumları kapat", { ask = null }) { ask = null; if (what == "gecmis") onClearHistory() else onSignOut() }
    }
}

@Composable
fun Confirm(title: String, text: String, action: String, onDismiss: () -> Unit, onConfirm: () -> Unit) = AlertDialog(
    onDismiss, { TextButton(onConfirm) { Text(action, color = nova.error) } }, dismissButton = { TextButton(onDismiss) { Text("Vazgeç", color = nova.text) } },
    title = { Text(title, style = MaterialTheme.typography.titleLarge) }, text = { Text(text, style = MaterialTheme.typography.bodyMedium) }, containerColor = nova.surface, titleContentColor = nova.text, textContentColor = nova.muted
)

@Composable
fun UpdatePanel(version: String, enabled: Boolean, state: UpdateState, onCheck: () -> Unit, onDownload: () -> Unit, onInstall: (java.io.File) -> Unit, auto: Boolean?, onAuto: (Boolean) -> Unit) {
    Panel(Modifier.fillMaxWidth(), padding = 18.dp) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            val (title, text) = when (state) {
                is UpdateState.Available -> "${Brand.NAME} ${state.info.versionName} hazır" to (state.note ?: state.info.notes.ifBlank { "Yeni sürümü indirip kurabilirsin." })
                is UpdateState.Downloading -> "${Brand.NAME} ${state.info.versionName} indiriliyor" to (if (state.fraction >= 1f) "Hazırlanıyor" else "%${(state.fraction * 100).toInt()} · ${Format.bytes(state.info.downloadSize)}")
                is UpdateState.Ready -> "${Brand.NAME} ${state.info.versionName} kurulmaya hazır" to "Kurulumu Android onaylatır. İndirmelerin ve ayarların korunur."
                is UpdateState.Failed -> "Güncelleme yapılamadı" to state.message
                UpdateState.Checking -> "${Brand.NAME} $version" to "Yeni sürüm aranıyor"
                UpdateState.Current -> "${Brand.NAME} $version" to "En yeni sürümü kullanıyorsun."
                UpdateState.Idle -> "${Brand.NAME} $version" to if (enabled) "Yeni sürümler GitHub'dan alınır." else "Bu derlemede güncelleme adresi tanımlı değil."
            }
            Text(title, style = MaterialTheme.typography.titleMedium, color = nova.text)
            Text(text, style = MaterialTheme.typography.bodyMedium, color = nova.muted)
            if (state is UpdateState.Downloading) NovaProgress(state.fraction)
            if (enabled) when (state) {
                is UpdateState.Available -> PrimaryButton("Güncellemeyi indir · ${Format.bytes(state.info.downloadSize)}", onDownload, Modifier.fillMaxWidth(), NovaIcons.Download)
                is UpdateState.Ready -> PrimaryButton("Kur", { onInstall(state.file) }, Modifier.fillMaxWidth(), NovaIcons.Up)
                is UpdateState.Downloading -> Unit
                else -> GhostButton("Güncellemeleri denetle", onCheck, icon = NovaIcons.Refresh, enabled = state != UpdateState.Checking)
            }
            if (enabled && auto != null) SwitchRow("Güncellemeleri kendiliğinden denetle", "Yeni sürüm çıkınca haber verir.", auto, onAuto)
        }
    }
}

@Composable
private fun Group(title: String, icon: ImageVector, color: Color, content: @Composable ColumnScope.() -> Unit) = Panel(Modifier.fillMaxWidth(), padding = 18.dp) {
    Row(Modifier.padding(bottom = 14.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) { Badge(icon, color); SectionTitle(title) }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
}

@Composable
private fun Label(title: String, value: String?) = Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
    Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, color = nova.text)
    value?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = nova.accentText) }
}

@Composable
private fun Stepper(title: String, value: Int, range: IntRange, onChange: (Int) -> Unit) {
    // Kayıt gecikirse art arda basışlar kaybolmasın diye sayı burada tutulur.
    var v by remember { mutableIntStateOf(value) }
    fun step(by: Int) { v = (v + by).coerceIn(range); onChange(v) }
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, color = nova.text)
        Row(Modifier.clip(CircleShape).background(nova.raised), verticalAlignment = Alignment.CenterVertically) {
            IconBtn(NovaIcons.Minus, "$title: azalt", { step(-1) }, enabled = v > range.first)
            Text("$v", Modifier.widthIn(min = 28.dp), style = MaterialTheme.typography.titleMedium, color = nova.text, textAlign = TextAlign.Center)
            IconBtn(NovaIcons.Plus, "$title: artır", { step(1) }, enabled = v < range.last)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> Choices(options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit) = FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
    options.forEach { (v, t) -> Pill(t, v == selected, { onSelect(v) }) }
}

/** Her renk ana sayfadaki panosu ve düğmesiyle gösterilir. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AccentChoices(selected: Accent, onSelect: (Accent) -> Unit) {
    val context = LocalContext.current; val dark = nova.dark
    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Accent.entries.filter { it != Accent.WALLPAPER || wallpaperColors }.forEach { a ->
            val c = remember(a, dark) { novaColors(a, dark, context) }
            Box(Modifier.size(52.dp).clip(CircleShape).then(if (a == selected) Modifier.border(3.dp, nova.text, CircleShape).padding(6.dp) else Modifier.padding(3.dp)).clip(CircleShape)
                .background(androidx.compose.ui.graphics.Brush.verticalGradient(listOf(c.heroLight, c.heroDeep))).selectable(a == selected, role = androidx.compose.ui.semantics.Role.RadioButton) { onSelect(a) }.semantics { contentDescription = a.label }, Alignment.Center) {
                if (a == Accent.WALLPAPER) Icon(NovaIcons.Image, null, Modifier.size(20.dp), tint = c.spark) else Box(Modifier.size(17.dp).clip(CircleShape).background(c.spark))
            }
        }
    }
}

@Composable
private fun Template(title: String, value: String, onChange: (String) -> Unit) {
    var text by rememberSaveable { mutableStateOf(value) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Label(title, null)
        BasicTextField(text, { text = it.take(120); onChange(text) }, Modifier.fillMaxWidth().clip(ControlShape).background(nova.raised).padding(horizontal = 12.dp, vertical = 14.dp).semantics { contentDescription = title },
            textStyle = MaterialTheme.typography.bodyMedium.copy(color = nova.text), cursorBrush = SolidColor(nova.accentText), singleLine = true)
        Text("Örnek: ${Names.apply(text, "Başlık", "Sanatçı", "YouTube", "1080p")}", style = MaterialTheme.typography.bodySmall, color = nova.muted)
    }
}
