package com.nova.downloader.browser

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.nova.downloader.analyzer.BasketState
import com.nova.downloader.analyzer.ImageBasket
import com.nova.downloader.core.Urls
import com.nova.downloader.ui.*

/** Toplamayı açıp kapatır; gerekirse baloncuk için Android iznini ister. */
@Composable
fun rememberCollecting(basket: ImageBasket): (Boolean) -> Unit {
    val context = LocalContext.current
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { if (basket.state.value.on) Bubble.show(context) }
    return { on ->
        basket.turn(on)
        if (on && !Bubble.show(context) && !Bubble.allowed(context))
            runCatching { ask.launch(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))) }
    }
}

@Composable
fun BasketPanel(s: BasketState, onPick: () -> Unit, onRetry: (String) -> Unit, onClear: () -> Unit, onTurn: (Boolean) -> Unit, modifier: Modifier = Modifier) = Panel(modifier.fillMaxWidth()) {
    var sure by remember(s.round, s.items.isEmpty()) { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SwitchRow("Fotoğraf toplama baloncuğu", "Gezerken fotoğrafları biriktirir, indirmez. Sonra aralarından seçersin.", s.on, onTurn)
        if (s.on && !s.bubble) {
            Text("Baloncuğun diğer uygulamaların üzerinde durması için izin gerekiyor. Düğme soluksa ya da erişim reddedilirse: telefonun Ayarlar > Uygulamalar > Zembil sayfasında sağ üstteki üç noktadan \"Kısıtlanmış ayarlara izin ver\" (ya da benzeri) seçeneğine dokun.", style = MaterialTheme.typography.bodySmall, color = nova.warn)
            GhostButton("İzin ver", { onTurn(true) }, Modifier.fillMaxWidth())
        }
        if (s.on) Text("Diğer uygulamalarda: sayfanın bağlantısını kopyalayıp baloncuğa dokun ya da Paylaş > Fotoğrafları topla'yı seç. Zembil'in tarayıcısında kendiliğinden toplar.", style = MaterialTheme.typography.bodySmall, color = nova.muted)
        if (s.busy > 0) { NovaProgress(null); Text("Sayfadaki fotoğraflar aranıyor", style = MaterialTheme.typography.bodyMedium, color = nova.text) }
        else s.last?.let { r ->
            val site = Urls.host(r.url)
            Text(if (r.error != null) "$site: ${r.error}" else if (r.added == 0) "$site: yeni fotoğraf bulunamadı" else "$site: ${r.added} yeni fotoğraf", style = MaterialTheme.typography.bodyMedium, color = if (r.error != null) nova.error else nova.text)
            if (r.added == 0) GhostButton("Yeniden dene", { onRetry(r.url) }, Modifier.fillMaxWidth(), NovaIcons.Refresh)
        }
        if (s.items.isNotEmpty()) {
            PrimaryButton("${s.items.size} fotoğraftan seç", onPick, Modifier.fillMaxWidth(), NovaIcons.Image)
            GhostButton(if (sure) "Emin misin? Boşalt" else "Listeyi boşalt", { if (sure) onClear() else sure = true }, Modifier.fillMaxWidth(), NovaIcons.Trash, danger = true)
        }
    }
}
