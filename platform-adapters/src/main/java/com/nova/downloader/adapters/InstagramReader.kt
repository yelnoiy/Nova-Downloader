package com.nova.downloader.adapters

import com.nova.downloader.analyzer.InstagramEmbed
import com.nova.downloader.analyzer.InstagramPost
import com.nova.downloader.analyzer.PageFetcher
import com.nova.downloader.analyzer.PageSniffer
import com.nova.downloader.core.Brand
import com.nova.downloader.core.ErrorKind
import com.nova.downloader.core.NovaException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Gönderiyi sırayla şuralardan okur: gömme sayfası (doğrudan istek), gömme sayfası (telefonun tarayıcısında), gönderinin kendi sayfası.
 * Instagram, tarayıcı adıyla gelen doğrudan isteğe içi boş bir sayfa yollar. Bu yüzden istek uygulamanın kendi adıyla ve oturumsuz yapılır.
 * O da sonuç vermezse aynı sayfa telefonun tarayıcısında açılır.
 */
class InstagramReader(private val fetcher: PageFetcher, private val sniffer: PageSniffer? = null, private val base: String = "https://www.instagram.com") {
    // Video ve görsel adaptörü aynı bağlantıyı peş peşe dener; ilki bulamadıysa ikincisi aynı sayfaları yeniden açmaz.
    @Volatile private var missed: Pair<String, Long>? = null

    /** Doğrudan isteğin sonucu. [video]: gönderi video ama adresi sayfada yok. [read]: sayfa okunabildi, tarayıcıda açmak yeni bir şey vermez. */
    data class Quick(val code: String?, val post: InstagramPost?, val video: Boolean, val read: Boolean, /** Adresi olmayan videonun kapağı ve yazarı. */ val cover: InstagramPost? = null, /** Bütün öğeleri görülen ama bir videosunun adresi eksik olan gönderi. */ val seen: InstagramPost? = null)

    // Ön bilgi ile asıl okuma aynı anda sorar; siteye tek istek gider.
    private val lock = Mutex()
    private var recent: Triple<String, Quick, Long>? = null

    /** Az önce hiçbir yerde bulunamadıysa null döner. */
    suspend fun quick(url: String): Quick? = lock.withLock {
        recent?.takeIf { it.first == url && missed == null && System.nanoTime() - it.third < SHARE_NS }?.second ?: ask(url).also { q -> recent = q?.let { Triple(url, it, System.nanoTime()) } }
    }

    private suspend fun ask(url: String): Quick? {
        missed?.let { (u, at) -> missed = null; if (u == url && System.nanoTime() - at < REPEAT_NS) return null }
        val code = InstagramEmbed.code(url) ?: if (InstagramEmbed.isShareLink(url)) quiet { InstagramEmbed.code(fetcher.open(url).url) } else return Quick(null, null, false, true)
        val post = code?.let { quiet { InstagramEmbed.parse(fetcher.text(embed(it), OPEN)) } }
        val hidden = post != null && !post.partial && post.items.size == 1 && post.items[0].let { it.isVideo && it.video == null }
        return Quick(code, good(url, post), hidden || InstagramEmbed.isVideoLink(url), hidden, post.takeIf { hidden }, post?.takeIf { !it.partial })
    }

    /** Sayfaları telefonun tarayıcısında açar; saniyeler sürebilir. */
    suspend fun slow(url: String, quick: Quick): Pair<String, InstagramPost>? {
        val code = quick.code
        if (code == null && !InstagramEmbed.isShareLink(url)) return null
        if (code != null && !quick.read) shown(embed(code), code) { good(url, it) }?.let { return code to it }
        return shown(if (code != null) "$base/p/$code/" else url, code) { good(url, it) }?.let { (code ?: "gonderi") to it }.also { if (it == null) missed = url to System.nanoTime() }
    }

    private fun embed(code: String) = "$base/p/$code/embed/captioned/"
    private fun good(url: String, p: InstagramPost?) = p?.takeIf { it.complete && !(InstagramEmbed.isVideoLink(url) && it.items.none { i -> i.isVideo }) }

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
        const val SHARE_NS = 15_000_000_000L
        const val REPEAT_NS = 90_000_000_000L
    }
}
