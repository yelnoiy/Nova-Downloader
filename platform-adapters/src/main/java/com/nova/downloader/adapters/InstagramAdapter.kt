package com.nova.downloader.adapters

import com.nova.downloader.analyzer.InstagramEmbed
import com.nova.downloader.analyzer.InstagramPost
import com.nova.downloader.core.ErrorKind
import com.nova.downloader.core.ImageItem
import com.nova.downloader.core.MediaAnalysis
import com.nova.downloader.core.MediaKind
import com.nova.downloader.core.Names
import com.nova.downloader.core.NovaException
import com.nova.downloader.core.PlatformAdapter
import com.nova.downloader.core.Quality
import com.nova.downloader.core.Section
import com.nova.downloader.core.Transport
import com.nova.downloader.core.Urls
import com.nova.downloader.core.VideoSource

/** Herkese açık gönderiyi [reader] ile okur; giriş gerekmez. Olmazsa [fallback] (yt-dlp) denenir. Site hepsini geri çevirirse bunun giriş zorunluluğu olduğu iddia edilmez. */
class InstagramAdapter(
    private val reader: InstagramReader, override val section: Section, private val fallback: PlatformAdapter? = null
) : PlatformAdapter {
    override val id = if (section == Section.VIDEO) "instagram-video" else "instagram"
    override val displayName = "Instagram"
    override val priority = if (section == Section.VIDEO) 50 else 45
    override val loginUrl = "https://www.instagram.com/accounts/login/"
    override fun matches(url: String) = Urls.hostIs(url, "instagram.com")
    override fun browserUrl(url: String) = InstagramEmbed.code(url)?.let { "https://www.instagram.com/p/$it/embed/captioned/" } ?: url

    override suspend fun analyze(url: String): MediaAnalysis? {
        val quick = reader.quick(url)
        quick?.post?.let { return result(url, quick.code!!, it) }
        val video = quick?.video == true
        // Adresi gömme sayfasında bulunmayan videoda gizli sayfaları beklemek yerine doğrudan yt-dlp'ye sorulur.
        if (video && fallback == null) throw NovaException(ErrorKind.BLOCKED)
        var failure: NovaException? = null
        suspend fun ask() = try { fallback?.analyze(url)?.let { withPhotos(it, quick) } } catch (e: NovaException) { failure = e; null }
        if (video) ask()?.let { return it }
        quick?.let { reader.slow(url, it) }?.let { (code, post) -> return result(url, code, post) }
        if (!video) ask()?.let { return it }
        failure?.let { e ->
            throw if (e.kind in setOf(ErrorKind.NETWORK, ErrorKind.TIMEOUT, ErrorKind.RATE_LIMITED, ErrorKind.DRM)) e else NovaException(ErrorKind.BLOCKED, e.detail, cause = e)
        }
        if (InstagramEmbed.code(url) == null && !InstagramEmbed.isShareLink(url)) return null
        throw NovaException(ErrorKind.BLOCKED)
    }

    /** yt-dlp yalnızca videoları verir; karışık gönderinin sayfada görülen fotoğrafları kaybolmasın. */
    private fun withPhotos(m: MediaAnalysis, quick: InstagramReader.Quick?): MediaAnalysis {
        val seen = quick?.seen ?: return m
        return result(m.pageUrl, quick.code ?: return m, seen).images.takeIf { it.isNotEmpty() }?.let { m.copy(images = it) } ?: m
    }

    /** Adresi hemen gelen gönderide gereksizdir; yalnızca yt-dlp beklenecekse kapak ve açıklama önden gösterilir. */
    override suspend fun preview(url: String): MediaAnalysis? {
        if (fallback == null) return null
        val cover = reader.quick(url)?.cover ?: return null
        val i = cover.items[0]
        return VideoSiteAdapter.early(url, title(cover) ?: "Instagram videosu", displayName, cover.author, i.thumb ?: i.image, (i.height ?: 1) >= (i.width ?: 0))
    }

    private fun title(post: InstagramPost) = post.caption?.lineSequence()?.firstOrNull { it.isNotBlank() }?.trim()?.take(80)

    private fun result(url: String, code: String, post: InstagramPost): MediaAnalysis {
        val headers = mapOf("Referer" to "https://www.instagram.com/")
        val title = title(post) ?: "Instagram $code"
        val clips = post.items.filter { it.video != null }
        val videos = clips.mapIndexed { i, v ->
            val height = if (v.width != null && v.height != null) minOf(v.width!!, v.height!!) else 0
            VideoSource("ig$i", v.video!!, if (clips.size > 1) "Video ${i + 1}" else title, Transport.HTTP, listOf(Quality(height, v.width, directUrl = v.video, measure = listOf(v.video!!))), hasAudioOnly = true, headers = headers, previewUrl = v.video)
        }
        val images = post.items.filter { !it.isVideo }.mapNotNull { p -> p.image?.let { ImageItem(it, p.thumb ?: it, width = p.width, height = p.height, headers = headers) } }
        val kind = when { videos.isNotEmpty() && !(section == Section.IMAGE && images.isNotEmpty()) -> MediaKind.VIDEO; images.size > 1 -> MediaKind.GALLERY; else -> MediaKind.IMAGE }
        return MediaAnalysis(url, kind, title, displayName, post.author, post.items.firstNotNullOfOrNull { it.thumb ?: it.image }, videos = videos, images = images,
            folder = listOfNotNull(post.author, code).joinToString("/") { Names.sanitize(it) })
    }
}
