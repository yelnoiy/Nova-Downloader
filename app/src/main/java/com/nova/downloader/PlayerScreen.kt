package com.nova.downloader

import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.CircleShape
import android.net.Uri
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.nova.downloader.core.FileTypes
import com.nova.downloader.ui.*

data class PlayerRequest(val url: String, val title: String, val headers: Map<String, String> = emptyMap(), /** adres, dosya adı */ val subtitles: List<Pair<String, String>> = emptyList(), /** Kilitli klasörden açıldı. */ val secret: Boolean = false, /** Sesi ayrı duran önizlemelerde sesin adresi. */ val audio: String? = null)
data class ViewItem(val url: String, val thumb: String, val headers: Map<String, String>, /** Videoysa oynatılacak dosya. */ val video: PlayerRequest? = null, /** Telefondaki dosya; videonun kapağı ondan okunur. */ val file: java.io.File? = null)
data class ViewerRequest(val items: List<ViewItem>, val start: Int, val secret: Boolean = false)

@Composable
fun PlayerScreen(r: PlayerRequest, onClose: () -> Unit) = Box(Modifier.fillMaxSize().background(Color.Black)) { VideoBox(r); TopBar(r.title, onClose) }

@OptIn(UnstableApi::class)
@Composable
private fun VideoBox(r: PlayerRequest) {
    val context = LocalContext.current
    var position by rememberSaveable(r.url) { mutableLongStateOf(0L) }
    var error by remember(r) { mutableStateOf(false) }
    val player = remember(r) {
        ExoPlayer.Builder(context).setHandleAudioBecomingNoisy(true)
            .setAudioAttributes(androidx.media3.common.AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true).build().apply {
                val subs = r.subtitles.mapIndexed { i, (u, name) ->
                    MediaItem.SubtitleConfiguration.Builder(Uri.parse(u)).setMimeType(if (FileTypes.extOf(name) == "vtt") "text/vtt" else "application/x-subrip")
                        .setLanguage(name.substringBeforeLast('.').substringAfterLast('.', "")).setSelectionFlags(if (i == 0) C.SELECTION_FLAG_DEFAULT else 0).build()
                }
                setMediaSource(mediaSource(context, mediaItem(r.url).setSubtitleConfigurations(subs).build(), r.audio, r.headers), position)
                addListener(object : Player.Listener { override fun onPlayerError(e: PlaybackException) { error = true } })
                prepare(); playWhenReady = true
            }
    }
    DisposableEffect(player) { onDispose { position = player.currentPosition; player.release() } }
    LifecycleResumeEffect(player) { onPauseOrDispose { player.pause() } }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView({ PlayerView(it).apply { keepScreenOn = true; setShowSubtitleButton(true) } }, Modifier.fillMaxSize(), update = { it.player = player }, onRelease = { it.player = null })
        if (error) Notice("Bu dosya telefonun oynatıcısında açılamadı. Biçimi desteklenmiyor ya da bağlantının süresi dolmuş olabilir.", Modifier.align(Alignment.Center).padding(24.dp).background(Color.Black))
    }
}

@Composable
private fun TopBar(title: String, onClose: () -> Unit) = Row(Modifier.statusBarsPadding().padding(12.dp).clip(CircleShape).background(Ink.copy(alpha = .72f)).padding(start = 4.dp, end = 20.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
    IconBtn(NovaIcons.Back, "Geri", onClose, tint = Color.White)
    Text(title, style = MaterialTheme.typography.titleSmall, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable
fun ViewerScreen(r: ViewerRequest, onClose: () -> Unit) {
    val pager = rememberPagerState(r.start) { r.items.size }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        HorizontalPager(pager, Modifier.fillMaxSize(), key = { it }) { i ->
            val item = r.items[i]
            // Aynı anda tek oynatıcı çalışır: yalnızca üzerinde durulan sayfada.
            if (item.video == null) Zoomable(item, pager.currentPage == i) else if (pager.settledPage == i) VideoBox(item.video)
            else item.file?.let { NetImage(LocalCover(it), null, Modifier.fillMaxSize(), scale = ContentScale.Fit) }
        }
        val at = "${pager.currentPage + 1} / ${r.items.size}"
        TopBar(r.items[pager.currentPage].video?.let { "$at · ${it.title}" } ?: at, onClose)
    }
}

@Composable
private fun Zoomable(item: ViewItem, current: Boolean) {
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    LaunchedEffect(current) { if (!current) { scale = 1f; offset = Offset.Zero } }
    Box(Modifier.fillMaxSize()
        .pointerInput(Unit) { detectTapGestures(onDoubleTap = { if (scale > 1f) { scale = 1f; offset = Offset.Zero } else scale = 2.5f }) }
        .pointerInput(Unit) {
            awaitEachGesture {
                awaitFirstDown(false)
                do {
                    val e = awaitPointerEvent()
                    // Büyütülmemişken tek parmak hareketi sayfa çevirmeye bırakılır.
                    if (e.changes.count { it.pressed } > 1 || scale > 1f) {
                        scale = (scale * e.calculateZoom()).coerceIn(1f, 6f)
                        val mx = size.width * (scale - 1) / 2; val my = size.height * (scale - 1) / 2
                        offset = (offset + e.calculatePan()).let { Offset(it.x.coerceIn(-mx, mx), it.y.coerceIn(-my, my)) }
                        e.changes.forEach { it.consume() }
                    }
                } while (e.changes.any { it.pressed })
            }
        }, Alignment.Center) {
        val m = Modifier.fillMaxSize().graphicsLayer { scaleX = scale; scaleY = scale; translationX = offset.x; translationY = offset.y }
        NetImage(item.thumb, null, m, item.headers, ContentScale.Fit)
        if (item.url != item.thumb) NetImage(item.url, "Görsel", m, item.headers, ContentScale.Fit)
    }
}
