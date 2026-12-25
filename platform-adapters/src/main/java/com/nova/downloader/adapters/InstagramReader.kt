package com.nova.downloader.adapters

import com.nova.downloader.analyzer.InstagramEmbed
import com.nova.downloader.analyzer.InstagramPost
import com.nova.downloader.analyzer.PageFetcher
import com.nova.downloader.analyzer.PageSniffer
import com.nova.downloader.core.Brand
import com.nova.downloader.core.ErrorKind
import com.nova.downloader.core.NovaException

/**
 * Gönderiyi sırayla şuralardan okur: gömme sayfası (doğrudan istek), gömme sayfası (telefonun tarayıcısında), gönderinin kendi sayfası.
 * Instagram, tarayıcı adıyla gelen doğrudan isteğe içi boş bir sayfa yollar. Bu yüzden istek uygulamanın kendi adıyla ve oturumsuz yapılır.
 * O da sonuç vermezse aynı sayfa telefonun tarayıcısında açılır.
 */
class InstagramReader(private val fetcher: PageFetcher, private val sniffer: PageSniffer? = null, private val base: String = "https://www.instagram.com") {
    // Video ve görsel adaptörü aynı bağlantıyı peş peşe dener; ilki bulamadıysa ikincisi aynı sayfaları yeniden açmaz.
    @Volatile private var missed: Pair<String, Long>? = null

    suspend fun read(url: String): Pair<String, InstagramPost>? {
        missed?.let { (u, at) -> missed = null; if (u == url && System.nanoTime() - at < REPEAT_NS) return null }
        return find(url).also { if (it == null) missed = url to System.nanoTime() }
    }

    private suspend fun find(url: String): Pair<String, InstagramPost>? {
        val code = InstagramEmbed.code(url) ?: if (InstagramEmbed.isShareLink(url)) quiet { InstagramEmbed.code(fetcher.open(url).url) } else return null
        fun good(p: InstagramPost?) = p?.takeIf { it.complete && !(InstagramEmbed.isVideoLink(url) && it.items.none { i -> i.isVideo }) }
        val embed = "$base/p/$code/embed/captioned/"
        if (code != null) {
            good(quiet { InstagramEmbed.parse(fetcher.text(embed, OPEN)) })?.let { return code to it }
            shown(embed, code, ::good)?.let { return code to it }
        }
        return shown(if (code != null) "$base/p/$code/" else url, code, ::good)?.let { (code ?: "gonderi") to it }
    }

    private suspend fun shown(address: String, code: String?, good: (InstagramPost?) -> InstagramPost?): InstagramPost? {
        var post: InstagramPost? = null
        sniffer?.html(address) { h -> post = good(InstagramEmbed.parse(h, code)); post != null }
        return post
    }

    /** Ağ sorunu olduğu gibi bildirilir; sitenin geri çevirmesi sonraki yolu denemeye engel değildir. */
    private suspend fun <T> quiet(block: suspend () -> T?): T? = try { block() } catch (e: NovaException) {
        if (e.kind in setOf(ErrorKind.NETWORK, ErrorKind.TIMEOUT)) throw e else null
    }

    private companion object {
        // Boş Cookie başlığı, varsa kayıtlı Instagram oturumunun eklenmesini önler.
        val OPEN = mapOf("User-Agent" to Brand.NAME, "Cookie" to "")
        const val REPEAT_NS = 90_000_000_000L
    }
}
