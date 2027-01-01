package com.nova.downloader

import android.app.KeyguardManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.net.Uri
import android.os.Build
import android.os.CancellationSignal
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.nova.downloader.core.FileTypes
import com.nova.downloader.core.Format
import com.nova.downloader.core.MediaKind
import com.nova.downloader.database.DownloadDao
import com.nova.downloader.database.DownloadEntity
import com.nova.downloader.settings.Confirm
import com.nova.downloader.ui.*
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

/** Telefonun parmak izi, yüz ya da ekran kilidi. */
object Identity {
    fun ready(c: Context) = c.getSystemService(KeyguardManager::class.java).isDeviceSecure

    /** [done]: başarılıysa null, değilse gösterilecek ileti; kullanıcı vazgeçtiyse boş metin. */
    fun ask(c: Context, done: (String?) -> Unit) {
        if (!ready(c)) return done(MISSING)
        val prompt = BiometricPrompt.Builder(c).setTitle("Kilitli klasör").setDescription("Açmak için kimliğini doğrula.").apply {
            if (Build.VERSION.SDK_INT >= 30) setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL)
            else @Suppress("DEPRECATION") setDeviceCredentialAllowed(true)
        }.build()
        prompt.authenticate(CancellationSignal(), c.mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) = done(null)
            override fun onAuthenticationError(code: Int, text: CharSequence?) = done(if (code in setOf(BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED, BiometricPrompt.BIOMETRIC_ERROR_CANCELED)) "" else text?.toString().orEmpty())
        })
    }

    const val MISSING = "Önce telefonun ayarlarından ekran kilidi (PIN, desen, şifre ya da parmak izi) kur."
}

@HiltViewModel
class VaultViewModel @Inject constructor(val vault: Vault, dao: DownloadDao, repo: com.nova.downloader.core.SettingsRepository) : ViewModel() {
    val settings = repo.settings.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val library = dao.observeDone().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
}

@Composable
fun VaultRoute(onBack: () -> Unit, onPlay: (PlayerRequest) -> Unit, onView: (ViewerRequest) -> Unit, vm: VaultViewModel = hiltViewModel()) {
    val c = LocalContext.current
    val vault = vm.vault
    val open by vault.open.collectAsStateWithLifecycle()
    val items by vault.items.collectAsStateWithLifecycle()
    val library by vm.library.collectAsStateWithLifecycle()
    val busy by vault.busy.collectAsStateWithLifecycle()
    val prefs by vm.settings.collectAsStateWithLifecycle()
    var error by remember { mutableStateOf<String?>(null) }
    val ask = { error = null; Identity.ask(c) { if (it == null) vault.open.value = true else error = it.ifEmpty { null } } }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { if (it.isNotEmpty()) vault.lockPicked(it) }
    LaunchedEffect(Unit) { if (!vault.open.value) ask() }
    if (!open) return VaultLocked(error, onBack, ask)
    VaultScreen(items, library.filter { it.fileUri != null && it.groupId?.startsWith("sub:") != true }, busy, onBack, { i, shown ->
        val uri = { f: String -> Uri.fromFile(vault.file(f)).toString() }
        when (i.kind) {
            MediaKind.AUDIO -> onPlay(PlayerRequest(uri(i.file), i.title, subtitles = i.subs.map { uri(it.file) to it.name }, secret = true))
            // Ekrandaki sırayla, fotoğraf ve videolar arasında kaydırarak geçilir.
            MediaKind.VIDEO, MediaKind.MOVIE, MediaKind.IMAGE -> shown.filter { it.kind == MediaKind.IMAGE || it.kind.moving }.let { l ->
                onView(ViewerRequest(l.map { v -> ViewItem(uri(v.file), uri(v.file), emptyMap(), if (v.kind.moving) PlayerRequest(uri(v.file), v.title, subtitles = v.subs.map { uri(it.file) to it.name }, secret = true) else null, vault.file(v.file)) }, l.indexOf(i).coerceAtLeast(0), secret = true))
            }
            else -> send(c, vault, i, Intent.ACTION_VIEW)
        }
    }, { send(c, vault, it, Intent.ACTION_SEND) }, { vault.lock(it) }, { vault.release(it) }, { vault.delete(it) }, { vault.file(it.file) }, prefs?.vaultGroups != false) { pick.launch(arrayOf("*/*")) }
}

private fun send(c: Context, vault: Vault, i: VaultItem, action: String) {
    val uri = FileProvider.getUriForFile(c, "${c.packageName}.dosya", vault.file(i.file), i.name)
    val type = FileTypes.mimeOf(i.name)
    val intent = (if (action == Intent.ACTION_SEND) Intent(action).setType(type).putExtra(Intent.EXTRA_STREAM, uri).apply { clipData = android.content.ClipData.newRawUri("", uri) } else Intent(action).setDataAndType(uri, type)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    try { c.startActivity(if (action == Intent.ACTION_SEND) Intent.createChooser(intent, i.name) else intent) } catch (e: ActivityNotFoundException) { Toast.makeText(c, "Bu dosyayı açacak bir uygulama yok.", Toast.LENGTH_LONG).show() }
}

@Composable
fun VaultLocked(error: String?, onBack: () -> Unit, onUnlock: () -> Unit) = Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 8.dp)) {
    ScreenHeader("Kilitli klasör", onBack = onBack)
    EmptyState(NovaIcons.Lock, "Klasör kilitli", error ?: "Parmak izin ya da ekran kilidinle açılır.") { PrimaryButton("Kilidi aç", onUnlock, icon = NovaIcons.Lock) }
}

/** Kilitli klasörün kategorileri; yalnızca içinde dosya olanlar görünür. */
enum class VaultGroup(val title: String) { PHOTO("Fotoğraf"), VIDEO("Video"), AUDIO("Ses"), OTHER("Diğer") }
private val MediaKind.moving get() = this == MediaKind.VIDEO || this == MediaKind.MOVIE
private val VaultItem.group get() = when { kind == MediaKind.IMAGE -> VaultGroup.PHOTO; kind.moving -> VaultGroup.VIDEO; kind == MediaKind.AUDIO -> VaultGroup.AUDIO; else -> VaultGroup.OTHER }

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun VaultScreen(
    items: List<VaultItem>, library: List<DownloadEntity>, busy: String?, onBack: () -> Unit, onOpen: (VaultItem, List<VaultItem>) -> Unit, onShare: (VaultItem) -> Unit,
    onLock: (List<DownloadEntity>) -> Unit, onRelease: (VaultItem) -> Unit, onDelete: (VaultItem) -> Unit, fileOf: (VaultItem) -> java.io.File, groups: Boolean = true, onPick: () -> Unit = {}
) {
    var sheet by remember { mutableStateOf<VaultItem?>(null) }
    var deleting by remember { mutableStateOf<VaultItem?>(null) }
    var adding by remember { mutableStateOf(false) }
    var wanted by rememberSaveable { mutableStateOf<VaultGroup?>(null) }
    val present = VaultGroup.entries.filter { g -> items.any { it.group == g } }
    // Son dosyası çıkarılan kategoride boş ekran kalmaz.
    val group = wanted?.takeIf { groups && it in present }
    val shown = if (group == null) items else items.filter { it.group == group }
    LazyVerticalGrid(GridCells.Adaptive(150.dp), Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 16.dp + LocalBottomSpace.current), verticalArrangement = Arrangement.spacedBy(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                ScreenHeader("Kilitli klasör", onBack = onBack) { IconBtn(NovaIcons.Plus, "Kitaplıktan ekle", { adding = true }, enabled = busy == null) }
                Notice(VAULT_WARNING, color = nova.warn)
                if (groups && items.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Pill("Tümü ${items.size}", group == null, { wanted = null })
                    present.forEach { g -> Pill("${g.title} ${items.count { it.group == g }}", g == group, { wanted = g }) }
                }
                if (busy != null) { Text(busy, style = MaterialTheme.typography.titleSmall, color = nova.text); NovaProgress(null) }
            }
        }
        if (items.isEmpty() && busy == null) item(span = { GridItemSpan(maxLineSpan) }) { EmptyState(NovaIcons.Lock, "Klasör boş", "Kitaplığından seçtiğin dosyalar buraya taşınır ve galeride görünmez.") { PrimaryButton("Kitaplıktan ekle", { adding = true }, icon = NovaIcons.Plus) } }
        items(shown, key = { it.file }) { i -> FileCard(i.name, i.kind, listOfNotNull(Format.bytes(i.size), i.quality).joinToString(" · "), if (i.kind == MediaKind.IMAGE) fileOf(i) else if (i.kind.moving || i.kind == MediaKind.AUDIO) LocalCover(fileOf(i)) else i.thumbnail, emptyMap(), false, { onOpen(i, shown) }, { sheet = i }, Modifier.animateItem()) }
    }
    sheet?.let { i ->
        ModalBottomSheet({ sheet = null }, containerColor = nova.surface) {
            Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(i.name, style = MaterialTheme.typography.titleMedium, color = nova.text)
                GhostButton("Paylaş", { sheet = null; onShare(i) }, Modifier.fillMaxWidth(), NovaIcons.Share)
                GhostButton("Kilitten çıkar", { sheet = null; onRelease(i) }, Modifier.fillMaxWidth(), NovaIcons.Folder, enabled = busy == null)
                GhostButton("Kalıcı olarak sil", { sheet = null; deleting = i }, Modifier.fillMaxWidth(), NovaIcons.Trash, enabled = busy == null, danger = true)
            }
        }
    }
    deleting?.let { i -> Confirm("Dosya silinsin mi?", "\"${i.name}\" kalıcı olarak silinir.", "Dosyayı sil", { deleting = null }) { deleting = null; onDelete(i) } }
    if (adding) ModalBottomSheet({ adding = false }, containerColor = nova.surface) {
        var picked by remember { mutableStateOf(emptySet<Long>()) }
        Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Kilitlenecek dosyaları seç", style = MaterialTheme.typography.titleMedium, color = nova.text)
            if (library.isEmpty()) Text("Kitaplıkta dosya yok. İndirme geçmişi kapalıysa inenler burada görünmez; telefondan seçebilirsin.", style = MaterialTheme.typography.bodyMedium, color = nova.muted)
            LazyColumn(Modifier.weight(1f, fill = false)) {
                items(library, key = { it.id }) { d ->
                    val on = d.id in picked
                    Row(Modifier.fillMaxWidth().clip(ControlShape).toggleable(on, role = Role.Checkbox) { picked = if (it) picked + d.id else picked - d.id }.padding(vertical = 6.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                        CheckDot(on); Thumb(d.thumbModel(), d.kind, Modifier.size(52.dp), d.imageHeaders())
                        Column(Modifier.weight(1f)) { Text(d.fileName, style = MaterialTheme.typography.titleSmall, color = nova.text, maxLines = 2, overflow = TextOverflow.Ellipsis); Text(Format.bytes(d.totalBytes), style = MaterialTheme.typography.bodySmall, color = nova.muted) }
                    }
                }
            }
            GhostButton("Telefondan seç", { adding = false; onPick() }, Modifier.fillMaxWidth(), NovaIcons.Folder)
            PrimaryButton(if (picked.isEmpty()) "Dosya seç" else "${picked.size} dosyayı kilitle", { adding = false; onLock(library.filter { it.id in picked }) }, Modifier.fillMaxWidth(), NovaIcons.Lock, picked.isNotEmpty())
        }
    }
}

const val VAULT_WARNING = "Zembil'i kaldırırsan ya da verilerini temizlersen buradaki dosyalar da silinir."

@Composable
fun CheckDot(on: Boolean) = Box(Modifier.size(26.dp).clip(CircleShape).background(if (on) nova.accent else nova.raised), Alignment.Center) { if (on) Icon(NovaIcons.Check, null, Modifier.size(15.dp), nova.onAccent) }
