package com.nova.downloader.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.nova.downloader.core.ErrorKind
import com.nova.downloader.core.Errors
import com.nova.downloader.core.NovaException
import com.nova.downloader.core.PlatformAdapter

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FailurePanel(error: NovaException, loginUrl: String?, onOpen: (String) -> Unit, pageUrl: String? = null) {
    val login = loginUrl?.takeIf { error.kind in setOf(ErrorKind.LOGIN_REQUIRED, ErrorKind.FORBIDDEN, ErrorKind.BLOCKED) }
    val page = pageUrl?.takeIf { error.kind in setOf(ErrorKind.BLOCKED, ErrorKind.UNSUPPORTED, ErrorKind.FORBIDDEN, ErrorKind.UNKNOWN) }
    Notice(Errors.userMessage(error), action = if (login == null && page == null) null else { {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            page?.let { GhostButton(if (error.kind == ErrorKind.BLOCKED) "Gönderiyi aç" else "Sayfayı aç", { onOpen(it) }, icon = NovaIcons.Globe) }
            login?.let { GhostButton(if (page == null) "Tarayıcıda giriş yap" else "Giriş yap", { onOpen(it) }, icon = NovaIcons.Globe.takeIf { page == null }) }
        }
    } })
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PlatformList(title: String, platforms: List<PlatformAdapter>) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionTitle(title)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            platforms.distinctBy { it.displayName }.forEach { p ->
                Row(Modifier.clip(ControlShape).background(nova.surface).border(1.dp, nova.line, ControlShape).padding(horizontal = 11.dp, vertical = 8.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
                    Text(p.displayName, style = MaterialTheme.typography.bodyMedium, color = nova.text)
                    if (!p.verified && platforms.any { it.verified }) Tag("deneysel", color = nova.warn)
                }
            }
        }
        if (platforms.any { !it.verified }) Text("Deneysel siteler canlı olarak henüz doğrulanmadı ve siteler değiştikçe bozulabilir.", style = MaterialTheme.typography.bodySmall, color = nova.muted)
    }
}

@Composable
fun SwitchRow(title: String, text: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).toggleable(checked, role = Role.Switch, onValueChange = onChange).padding(vertical = 6.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = nova.text)
            text?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = nova.muted) }
        }
        Switch(checked, null, colors = SwitchDefaults.colors(uncheckedTrackColor = nova.raised, uncheckedBorderColor = nova.line, uncheckedThumbColor = nova.muted))
    }
}
