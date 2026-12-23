package com.nova.downloader.adapters

import com.nova.downloader.analyzer.PageFetcher
import com.nova.downloader.core.ErrorKind
import com.nova.downloader.core.FileItem
import com.nova.downloader.core.ImageItem
import com.nova.downloader.core.MediaAnalysis
import com.nova.downloader.core.MediaKind
import com.nova.downloader.core.Names
import com.nova.downloader.core.NovaException
import com.nova.downloader.core.PlatformAdapter
import com.nova.downloader.core.Section
import com.nova.downloader.core.Urls
import org.json.JSONException
import org.json.JSONObject

/** Pixiv eserleri: başlık, sanatçı, bütün sayfalar ve özgün görseller. Kısıtlı eserler kullanıcının kendi oturumunu ister. */
class PixivAdapter(private val fetcher: PageFetcher, private val base: String = "https://www.pixiv.net") : PlatformAdapter {
    override val id = "pixiv"
    override val displayName = "Pixiv"
    override val section = Section.IMAGE
    override val loginUrl = "https://accounts.pixiv.net/login"
    override val priority = 100

    override fun matches(url: String) = artworkId(url) != null

    override suspend fun analyze(url: String): MediaAnalysis {
        val id = artworkId(url) ?: throw NovaException(ErrorKind.INVALID_URL)
        val info = call("/ajax/illust/$id", id) as JSONObject
        val title = info.str("illustTitle") ?: info.str("title") ?: "Pixiv $id"
        val artist = info.str("userName") ?: "Bilinmeyen sanatçı"
        val folder = "${Names.sanitize(artist)}/${Names.sanitize("$title ($id)")}"
        val thumb = info.optJSONObject("urls")?.str("regular")
        val page = "https://www.pixiv.net/artworks/$id"
        if (info.optInt("illustType") == UGOIRA) {
            // Hareketli eserler karelerden oluşur; Pixiv bunları ZIP olarak sunar.
            val zip = (call("/ajax/illust/$id/ugoira_meta", id) as JSONObject).let { it.str("originalSrc") ?: it.str("src") } ?: throw NovaException(ErrorKind.LOGIN_REQUIRED)
            return MediaAnalysis(page, MediaKind.FILE, title, displayName, artist, thumb, file = FileItem(zip, Names.sanitize("$title ($id) kareler") + ".zip", null, "application/zip", HEADERS), folder = folder)
        }
        val pages = call("/ajax/illust/$id/pages", id) as org.json.JSONArray
        val images = List(pages.length()) { i ->
            val p = pages.getJSONObject(i)
            val urls = p.getJSONObject("urls")
            // Oturumsuz erişimde kısıtlı eserlerin özgün adresi boş gelir.
            val original = urls.str("original") ?: throw NovaException(ErrorKind.LOGIN_REQUIRED, "Bu Pixiv eseri giriş istiyor.")
            ImageItem(original, urls.str("small") ?: urls.str("regular") ?: original, p.num("width")?.toInt(), p.num("height")?.toInt(), headers = HEADERS)
        }
        if (images.isEmpty()) throw NovaException(ErrorKind.UNSUPPORTED)
        return MediaAnalysis(page, if (images.size > 1) MediaKind.GALLERY else MediaKind.IMAGE, title, displayName, artist, images[0].thumbUrl, images = images, folder = folder)
    }

    private suspend fun call(path: String, id: String): Any {
        val o = try { JSONObject(fetcher.text(base + path, mapOf("Referer" to "https://www.pixiv.net/artworks/$id", "Accept" to "application/json"))) }
        catch (e: JSONException) { throw NovaException(ErrorKind.UNKNOWN, "Pixiv yanıtı okunamadı.", cause = e) }
        if (o.optBoolean("error")) throw NovaException(ErrorKind.LOGIN_REQUIRED, o.str("message"))
        return o.opt("body") ?: throw NovaException(ErrorKind.UNSUPPORTED)
    }

    companion object {
        private const val UGOIRA = 2
        val HEADERS = mapOf("Referer" to "https://www.pixiv.net/")
        private val PATH = Regex("/(?:[a-z]{2}/)?(?:artworks|i)/(\\d+)")
        fun artworkId(url: String): String? {
            if (!Urls.hostIs(url, "pixiv.net")) return null
            return PATH.find(url)?.groupValues?.get(1) ?: Regex("[?&]illust_id=(\\d+)").find(url)?.groupValues?.get(1)
        }
    }
}
