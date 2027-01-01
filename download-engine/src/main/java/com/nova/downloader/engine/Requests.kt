package com.nova.downloader.engine

import com.nova.downloader.core.AudioFormat
import com.nova.downloader.core.Container
import com.nova.downloader.core.FileItem
import com.nova.downloader.core.FileTypes
import com.nova.downloader.core.Format
import com.nova.downloader.core.ImageItem
import com.nova.downloader.core.MediaAnalysis
import com.nova.downloader.core.MediaKind
import com.nova.downloader.core.Names
import com.nova.downloader.core.NovaSettings
import com.nova.downloader.core.Quality
import com.nova.downloader.core.SubtitleFormat
import com.nova.downloader.core.Transport
import com.nova.downloader.core.Urls
import com.nova.downloader.core.VideoSource
import com.nova.downloader.database.DownloadEntity

data class VideoChoice(
    val source: VideoSource, val quality: Quality?, val container: Container = Container.MP4, val audio: AudioFormat? = null,
    val subtitles: List<String> = emptyList(), val autoSubtitles: Boolean = false, val subtitleFormat: SubtitleFormat = SubtitleFormat.SRT, val asMovie: Boolean = false,
    /** false: ayardaki altyazı dili bu videoda istenmiyor. */
    val wish: Boolean = true, val clip: Clip? = null
)

/** Videonun indirilecek bölümü, saniye olarak; [end] boşsa sonuna kadar. */
data class Clip(val start: Long, val end: Long?) {
    /** Dosya adında iki nokta kullanılamaz. */
    val label get() = "${Format.duration(start)}-${end?.let(Format::duration) ?: "son"}".replace(':', '.')
}

/** Ekranlardaki seçimleri merkezi kuyruğun kayıtlarına çevirir. */
object Requests {
    /** SponsorBlock yalnızca YouTube videolarını bilir. */
    fun sponsored(page: String) = Urls.hostIs(page, "youtube.com", "youtu.be")

    fun video(m: MediaAnalysis, c: VideoChoice, s: NovaSettings): DownloadEntity {
        val title = if (m.videos.size > 1 && c.source.label.isNotBlank()) "${m.title} - ${c.source.label}".takeIf { c.source.label != m.title } ?: m.title else m.title
        val label = if (c.audio != null) "ses" else c.quality?.label?.takeIf { c.quality.height > 0 && !c.quality.upTo }
        val template = if (label == null) listOf("[{kalite}]", "({kalite})", "{kalite}").fold(s.videoTemplate) { t, part -> t.replace(part, "") } else s.videoTemplate
        val name = Names.apply(template, title, m.author, m.platform, label, c.source.playlistItem).let { if (c.clip == null) it else Names.sanitize("$it (${c.clip.label})") }
        val kind = when { c.audio != null || m.kind == MediaKind.AUDIO -> MediaKind.AUDIO; c.asMovie -> MediaKind.MOVIE; else -> MediaKind.VIDEO }
        // Doğrudan dosyadan ses ya da bölüm çıkarmak dönüştürme gerektirir; bu iş yt-dlp + FFmpeg'e verilir.
        val direct = c.source.transport == Transport.HTTP && c.audio == null && c.clip == null
        val size = (if (c.container == Container.WEBM && !direct) c.quality?.webmBytes else c.quality?.sizeBytes)?.takeIf { c.audio == null && c.clip == null } ?: -1
        // MP3'e ad ve kapak her zaman yazılır; diğer biçimlerde istenirse.
        val x = s.extras; val song = c.audio == AudioFormat.MP3
        val track = (c.source.track ?: title).takeIf { song || x.tags }; val artist = (c.source.artist ?: m.author).takeIf { song || x.tags }; val cover = (c.source.thumbnail ?: m.thumbnail).takeIf { song || x.cover }
        return DownloadEntity(
            url = c.quality?.directUrl?.takeIf { direct || c.source.transport == Transport.YTDLP } ?: c.source.url, pageUrl = m.pageUrl, title = title, fileName = name,
            folder = if (c.asMovie) Names.sanitize(m.title) else "", kind = kind, transport = if (direct) Transport.HTTP else Transport.YTDLP,
            thumbnail = c.source.thumbnail ?: m.thumbnail, platform = m.platform, quality = c.audio?.ext?.uppercase() ?: label, headers = headersToJson(c.source.headers),
            options = if (direct) (if (track == null && cover == null || kind == MediaKind.AUDIO) "{}" else YtOptions(track = track, artist = artist, cover = cover).toJson()) else YtOptions(selector(c), c.container, c.audio, c.subtitles.takeIf { c.audio == null }.orEmpty(), c.autoSubtitles, c.subtitleFormat, c.source.playlistItem,
                size,
                track, artist, cover,
                s.subtitle.code.takeIf { it.isNotEmpty() && c.wish && c.audio == null && c.subtitles.isEmpty() }, c.clip?.start, c.clip?.end,
                skip = if (x.sponsor && c.clip == null && sponsored(m.pageUrl)) x.parts.sorted().map { it.code } else emptyList(),
                chapters = x.chapters && c.clip == null && (c.audio == null || c.audio == AudioFormat.M4A), embedSubtitles = x.subtitles && c.audio == null).toJson(),
            totalBytes = size
        )
    }

    /** Telefondaki bir dosyadan yeni bir dosya üretme isteği; kaynak yerinde kalır. */
    fun convert(d: DownloadEntity, o: ConvertOptions): DownloadEntity {
        val stem = d.fileName.substringBeforeLast('.'); val size = o.targetBytes?.let(Format::bytes)
        return DownloadEntity(url = d.fileUri!!, pageUrl = d.pageUrl, title = d.title, fileName = Names.sanitize(if (size == null) stem else "$stem ($size)"), folder = d.folder, kind = if (size == null) MediaKind.AUDIO else d.kind,
            transport = Transport.CONVERT, thumbnail = d.thumbnail, platform = d.platform, quality = size ?: "MP3", headers = d.headers, options = o.toJson())
    }

    /** Düzenleme ekranındaki seçimlerle [d] dosyasından yeni bir dosya üretme isteği. */
    fun edit(d: DownloadEntity, o: EditOptions): DownloadEntity {
        val stem = d.fileName.substringBeforeLast('.')
        val name = when {
            o.output == EditOutput.JPG -> "$stem (${Format.duration(o.pieces[0].start / 1000).replace(':', '.')})"
            o.samePicture && o.sameSound && o.pieces[0].whole || o.output == EditOutput.GIF -> stem
            else -> "$stem (düzenlendi)"
        }
        return DownloadEntity(url = o.pieces[0].uri, pageUrl = d.pageUrl, title = d.title, fileName = Names.sanitize(name), folder = d.folder, kind = if (o.output.video && d.kind == MediaKind.MOVIE) MediaKind.MOVIE else o.output.kind,
            transport = Transport.CONVERT, thumbnail = d.thumbnail, platform = d.platform, quality = o.output.label, headers = d.headers, options = ConvertOptions(edit = o).toJson())
    }

    private fun selector(c: VideoChoice): String? {
        val sel = c.quality?.selector ?: return null
        val h = Regex("height=(\\d+)").find(sel)?.groupValues?.get(1) ?: return sel
        return when (c.container) {
            Container.WEBM -> "bv*[height=$h][ext=webm]+ba[ext=webm]/b[height=$h][ext=webm]"
            Container.MKV, Container.MP4 -> sel
        }
    }

    fun images(m: MediaAnalysis, picked: List<Int>, s: NovaSettings): List<DownloadEntity> = picked.map { i ->
        val item = m.images[i]
        DownloadEntity(
            url = item.url, pageUrl = m.pageUrl, title = m.title, fileName = imageName(m, i, s), folder = m.folder.orEmpty(), kind = MediaKind.IMAGE, transport = Transport.HTTP,
            thumbnail = item.thumbUrl, platform = m.platform, quality = item.width?.let { w -> item.height?.let { "$w×$it" } }, headers = headersToJson(item.headers), totalBytes = item.sizeBytes ?: -1
        )
    }

    fun zip(m: MediaAnalysis, picked: List<Int>, s: NovaSettings): DownloadEntity = DownloadEntity(
        url = m.pageUrl, pageUrl = m.pageUrl, title = m.title, fileName = Names.apply(s.imageTemplate, m.title, m.author, m.platform), folder = m.folder.orEmpty(),
        kind = MediaKind.GALLERY, transport = Transport.BUNDLE, thumbnail = m.thumbnail ?: m.images[picked[0]].thumbUrl, platform = m.platform, quality = "${picked.size} görsel",
        headers = headersToJson(m.images[picked[0]].headers), options = BundleTask.toJson(picked.map { BundleItem(m.images[it].url, imageName(m, it, s), m.images[it].headers) })
    )

    private fun imageName(m: MediaAnalysis, i: Int, s: NovaSettings): String {
        val ext = FileTypes.extOf(m.images[i].url).takeIf { it in FileTypes.image }
        val name = Names.apply(s.imageTemplate, m.title, m.author, m.platform, index = if (m.images.size > 1) i + 1 else null)
        return if (ext == null) name else "$name.$ext"
    }

    fun file(m: MediaAnalysis, f: FileItem) = DownloadEntity(
        url = f.url, pageUrl = m.pageUrl, title = f.name, fileName = f.name, folder = m.folder.orEmpty(), kind = MediaKind.FILE, transport = Transport.HTTP,
        thumbnail = m.thumbnail, platform = m.platform, headers = headersToJson(f.headers), totalBytes = f.sizeBytes ?: -1
    )
}
