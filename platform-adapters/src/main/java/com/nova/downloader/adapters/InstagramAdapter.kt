package com.nova.downloader.adapters

import com.nova.downloader.analyzer.InstagramEmbed
import com.nova.downloader.analyzer.InstagramPost
import com.nova.downloader.analyzer.PageFetcher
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

/**
 * Önce herkese açık gömme sayfasını okur; giriş gerekmez ve yt-dlp'yi beklemez.
 * Olmazsa [fallback] (yt-dlp) denenir. Site ikisini de geri çevirirse bunun giriş zorunluluğu olduğu iddia edilmez.
 */
class InstagramAdapter(
    private val fetcher: PageFetcher, override val section: Section, private val fallback: PlatformAdapter? = null, private val base: String = "https://www.instagram.com"
) : PlatformAdapter {
    override val id = if (section == Section.VIDEO) "instagram-video" else "instagram"
    override val displayName = "Instagram"
    override val priority = if (section == Section.VIDEO) 50 else 45
    override val loginUrl = "https://www.instagram.com/accounts/login/"
    override fun matches(url: String) = Urls.hostIs(url, "instagram.com")
    override fun browserUrl(url: String) = InstagramEmbed.code(url)?.let { embed("https://www.instagram.com", it) } ?: url

    private fun embed(host: String, code: String) = "$host/p/$code/embed/captioned/"

    override suspend fun analyze(url: String): MediaAnalysis? {
        val code = InstagramEmbed.code(url)
        var post: InstagramPost? = null
        var failure: NovaException? = null
        if (code != null) try { post = InstagramEmbed.parse(fetcher.text(embed(base, code))) } catch (e: NovaException) { failure = e }
        post?.takeIf { it.complete && !(InstagramEmbed.isVideoLink(url) && it.items.none { i -> i.isVideo }) }?.let { return result(url, code!!, it) }
        if (failure?.kind in setOf(ErrorKind.NETWORK, ErrorKind.TIMEOUT, ErrorKind.RATE_LIMITED)) throw failure!!
        try { fallback?.analyze(url)?.let { return it } } catch (e: NovaException) {
            throw if (e.kind in setOf(ErrorKind.NETWORK, ErrorKind.TIMEOUT, ErrorKind.RATE_LIMITED, ErrorKind.DRM)) e else NovaException(ErrorKind.BLOCKED, e.detail, cause = e)
        }
        if (code == null) return null
        throw NovaException(ErrorKind.BLOCKED, cause = failure)
    }

    private fun result(url: String, code: String, post: InstagramPost): MediaAnalysis {
        val headers = mapOf("Referer" to "https://www.instagram.com/")
        val title = post.caption?.lineSequence()?.firstOrNull { it.isNotBlank() }?.trim()?.take(80) ?: "Instagram $code"
        val clips = post.items.filter { it.video != null }
        val videos = clips.mapIndexed { i, v ->
            val height = if (v.width != null && v.height != null) minOf(v.width!!, v.height!!) else 0
            VideoSource("ig$i", v.video!!, if (clips.size > 1) "Video ${i + 1}" else title, Transport.HTTP, listOf(Quality(height, v.width, directUrl = v.video)), hasAudioOnly = true, headers = headers, previewUrl = v.video)
        }
        val images = post.items.filter { !it.isVideo }.mapNotNull { p -> p.image?.let { ImageItem(it, width = p.width, height = p.height, headers = headers) } }
        val kind = when { videos.isNotEmpty() && !(section == Section.IMAGE && images.isNotEmpty()) -> MediaKind.VIDEO; images.size > 1 -> MediaKind.GALLERY; else -> MediaKind.IMAGE }
        return MediaAnalysis(url, kind, title, displayName, post.author, post.items.firstNotNullOfOrNull { it.image }, videos = videos, images = images,
            folder = listOfNotNull(post.author, code).joinToString("/") { Names.sanitize(it) })
    }
}
