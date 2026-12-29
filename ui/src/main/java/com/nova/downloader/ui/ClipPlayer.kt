package com.nova.downloader.ui

import android.content.Context
import android.net.Uri
import android.view.TextureView
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import kotlinx.coroutines.delay

/** Telefondaki ya da internetteki medya; [audio] doluysa ses ayrı adresten eklenir. */
@OptIn(UnstableApi::class)
fun mediaSource(context: Context, item: MediaItem, audio: String? = null, headers: Map<String, String> = emptyMap()): MediaSource {
    val http = DefaultHttpDataSource.Factory().setAllowCrossProtocolRedirects(true).setDefaultRequestProperties(headers)
    val factory = DefaultMediaSourceFactory(DefaultDataSource.Factory(context, http))
    val main = factory.createMediaSource(item)
    return if (audio == null) main else MergingMediaSource(main, factory.createMediaSource(MediaItem.fromUri(audio)))
}

/** Yayın listelerinin adresi her zaman uzantıyla bitmez; türü adresten anlaşılıyorsa oynatıcıya söylenir. */
fun mediaItem(url: String): MediaItem.Builder {
    val path = url.substringBefore('?').lowercase()
    return MediaItem.Builder().setUri(Uri.parse(url)).apply { if ("m3u8" in path) setMimeType(MimeTypes.APPLICATION_M3U8) else if (path.endsWith(".mpd")) setMimeType(MimeTypes.APPLICATION_MPD) }
}

/** Önizlemede gösterilen düzenlemeler. */
data class ClipLook(val degrees: Int = 0, val mirror: Boolean = false, val flip: Boolean = false, val speed: Float = 1f, val volume: Float = 1f)

@Stable
class ClipPlayerState {
    var playing by mutableStateOf(false); internal set
    /** Milisaniye. */
    var position by mutableLongStateOf(0L); internal set
    var duration by mutableLongStateOf(0L); internal set
    var error by mutableStateOf(false); internal set
    internal var player: ExoPlayer? = null
    fun pause() { player?.pause() }
}

/** [startMs]-[endMs] arasını döngüyle oynatan küçük oynatıcı. Dokununca durur ya da sürer; [overlay] görüntünün tam üstüne çizilir. */
@OptIn(UnstableApi::class)
@Composable
fun ClipPlayer(
    url: String, state: ClipPlayerState, modifier: Modifier = Modifier, audio: String? = null, headers: Map<String, String> = emptyMap(), startMs: Long = 0, endMs: Long? = null,
    autoPlay: Boolean = false, look: ClipLook = ClipLook(), overlay: @Composable BoxScope.() -> Unit = {}
) {
    val context = LocalContext.current
    var ratio by remember(url) { mutableFloatStateOf(0f) }
    var loading by remember(url) { mutableStateOf(true) }
    val from by rememberUpdatedState(startMs); val to by rememberUpdatedState(endMs)
    val player = remember(url, audio, headers) {
        ExoPlayer.Builder(context).setHandleAudioBecomingNoisy(true).setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true).build().apply {
            setMediaSource(mediaSource(context, mediaItem(url).build(), audio, headers), startMs); playWhenReady = autoPlay; prepare()
        }
    }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) { state.playing = isPlaying }
            override fun onVideoSizeChanged(s: VideoSize) { if (s.width > 0 && s.height > 0) ratio = s.width * s.pixelWidthHeightRatio / s.height }
            override fun onPlayerError(e: PlaybackException) { state.error = true; loading = false }
            override fun onPlaybackStateChanged(s: Int) {
                loading = s == Player.STATE_BUFFERING
                if (s == Player.STATE_READY && player.duration > 0) state.duration = player.duration
                if (s == Player.STATE_ENDED) player.seekTo(from)
            }
        }
        player.addListener(listener); state.player = player; state.error = false
        onDispose { if (state.player === player) state.player = null; state.playing = false; player.release() }
    }
    LifecycleResumeEffect(player) { onPauseOrDispose { player.pause() } }
    LaunchedEffect(player) {
        while (true) {
            val at = player.currentPosition; state.position = at
            if (player.isPlaying && (to?.let { at >= it } == true || at < from - 1000)) player.seekTo(from)
            delay(80)
        }
    }
    // Çubuk sürüklenirken her adımda değil, kısa bir duraksamada o kareye gidilir.
    var seen by remember(player) { mutableStateOf(startMs to endMs) }
    LaunchedEffect(player, startMs, endMs) {
        if (seen == startMs to endMs) return@LaunchedEffect
        delay(120)
        val startMoved = seen.first != startMs; seen = startMs to endMs
        if (startMoved || player.isPlaying) player.seekTo(startMs) else endMs?.let { player.seekTo((it - 50).coerceAtLeast(startMs)) }
    }
    LaunchedEffect(player, look.speed) { player.playbackParameters = PlaybackParameters(look.speed) }
    LaunchedEffect(player, look.volume) { player.volume = look.volume.coerceIn(0f, 1f) }

    fun toggle() { if (player.isPlaying) player.pause() else { val at = player.currentPosition; if (at < startMs || endMs != null && at >= endMs - 100) player.seekTo(startMs); player.play() } }

    BoxWithConstraints(modifier.clip(CardShape).background(Color.Black).clickable(role = Role.Button) { toggle() }.semantics { contentDescription = if (state.playing) "Önizlemeyi duraklat" else "Önizlemeyi oynat" }, Alignment.Center) {
        val side = look.degrees % 180 != 0
        val shown = (if (ratio > 0f) ratio else 16 / 9f).let { if (side) 1 / it else it }
        // Döndürülmüş hâli kutuya sığacak en büyük boy.
        val width = minOf(maxWidth, maxHeight * shown); val height = width / shown
        Box(Modifier.size(width, height), Alignment.Center) {
            AndroidView({ TextureView(it) }, Modifier.graphicsLayer { scaleX = if (look.mirror) -1f else 1f; scaleY = if (look.flip) -1f else 1f }.graphicsLayer { rotationZ = look.degrees.toFloat() }
                .requiredSize(if (side) height else width, if (side) width else height), update = { player.setVideoTextureView(it) }, onRelease = { player.clearVideoTextureView(it) })
            overlay()
        }
        if (state.error) Text("Önizleme açılamadı. Biçim desteklenmiyor ya da site izin vermiyor olabilir.", Modifier.padding(20.dp), style = MaterialTheme.typography.bodyMedium, color = Color.White, textAlign = TextAlign.Center)
        else if (loading) CircularProgressIndicator(Modifier.size(40.dp), Color.White, 3.dp)
        else if (!state.playing) Box(Modifier.size(58.dp).clip(CircleShape).background(nova.accent), Alignment.Center) { Icon(NovaIcons.PlayFill, null, Modifier.size(26.dp), nova.onAccent) }
    }
}

@Composable
private fun sliderColors() = SliderDefaults.colors(thumbColor = nova.accentText, activeTrackColor = nova.accentText, inactiveTrackColor = nova.line)

/** Videonun kullanılacak kısmını iki ucundan sürükleyerek seçtirir. Süreler milisaniyedir; bitiş sona dayanınca null olur. */
@kotlin.OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun ClipRange(length: Long, startMs: Long, endMs: Long?, modifier: Modifier = Modifier, onChange: (Long, Long?) -> Unit) {
    if (length <= 0) return
    val least = minOf(500L, length)
    val a = startMs.coerceIn(0, length - least); val b = (endMs ?: length).coerceIn(a + least, length)
    RangeSlider(a.toFloat()..b.toFloat(), { r ->
        val movedStart = Math.abs(r.start - a) > Math.abs(r.endInclusive - b)
        val s = if (movedStart) r.start.toLong().coerceIn(0, b - least) else a
        val e = if (movedStart) b else r.endInclusive.toLong().coerceIn(a + least, length)
        onChange(s, e.takeIf { it < length })
    }, modifier.fillMaxWidth(), valueRange = 0f..length.toFloat(), colors = sliderColors())
}

/** Başlığı ve değeri üstünde yazan çubuk. */
@Composable
fun LevelSlider(title: String, value: Int, range: IntRange, label: String, modifier: Modifier = Modifier, onChange: (Int) -> Unit) = Column(modifier.fillMaxWidth()) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, color = nova.text)
        Text(label, style = MaterialTheme.typography.titleSmall, color = nova.muted)
    }
    Slider(value.toFloat(), { onChange(Math.round(it)) }, Modifier.fillMaxWidth().semantics { contentDescription = title }, valueRange = range.first.toFloat()..range.last.toFloat(), colors = sliderColors())
}
