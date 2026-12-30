package com.nova.downloader

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nova.downloader.engine.LiveProgress
import com.nova.downloader.engine.Tray
import com.nova.downloader.ui.*
import kotlinx.coroutines.delay

fun Tray.text(): String = when {
    !finished -> (if (total == 1) "" else "${done + failed}/$total ") + (if (convert) "dönüştürülüyor" else "iniyor")
    failed == 0 -> if (total == 1) (if (convert) "Hazır" else "İndirildi") else "$done dosya ${if (convert) "hazır" else "indirildi"}"
    done == 0 -> (if (total == 1) "" else "$failed dosya ") + if (convert) "dönüştürülemedi" else "indirilemedi"
    else -> if (convert) "$done hazır, $failed dönüştürülemedi" else "$done indirildi, $failed indirilemedi"
}.replaceFirstChar { if (it == 'i') "İ" else it.uppercase() }

/** Hangi ekranda olunursa olunsun son indirmelerin durumunu gösterir; bitince kendiliğinden kapanır. */
@Composable
fun TrayBar(tray: Tray?, live: Map<Long, LiveProgress>, onSeen: (Tray) -> Unit, onOpen: () -> Unit, backdrop: Backdrop? = null, shown: Boolean = true) {
    // Kapanış canlandırması sırasında yazı kaybolmasın.
    var last by remember { mutableStateOf(tray) }
    if (tray != null) last = tray
    LaunchedEffect(tray) { if (tray?.finished == true) { delay(if (tray.failed > 0) 8_000 else 4_000); onSeen(tray) } }
    AnimatedVisibility(tray != null && shown, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
        val t = last ?: return@AnimatedVisibility
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp).then(if (backdrop != null) Modifier.liquidGlass(backdrop, CardShape, 26.dp, nova.raised) else Modifier.clip(CardShape).background(nova.raised)).clickable(role = Role.Button, onClickLabel = "İndirmeleri aç", onClick = onOpen).padding(horizontal = 18.dp, vertical = 15.dp), Arrangement.spacedBy(10.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(if (!t.finished) NovaIcons.Download else if (t.failed > 0) NovaIcons.Alert else NovaIcons.Check, null, Modifier.size(20.dp), if (t.finished && t.failed > 0) nova.error else nova.accentText)
                Text(t.text(), Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.titleSmall, color = nova.text)
                if (t.finished && t.total == 1 && t.done == 1) Text(t.name, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = nova.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (!t.finished) NovaProgress(if (t.total == 1) live[t.pending.first()]?.fraction else (t.done + t.failed + t.pending.sumOf { (live[it]?.fraction ?: 0f).toDouble() }.toFloat()) / t.total)
        }
    }
}
