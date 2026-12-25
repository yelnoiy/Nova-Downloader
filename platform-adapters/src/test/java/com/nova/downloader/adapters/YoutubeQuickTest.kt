package com.nova.downloader.adapters

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.nova.downloader.core.*
import com.nova.downloader.engine.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class YoutubeQuickTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val tried = mutableListOf<Boolean>()
    private fun video(h: Int) = """{"title":"V","formats":[{"ext":"mp4","vcodec":"avc1","acodec":"mp4a","height":$h,"width":${h * 2}}]}"""
    private fun best(cookie: String? = null, answer: (Boolean) -> String): Int = runBlocking {
        tried.clear()
        val yt = object : YtDlp {
            override suspend fun run(url: String, args: List<Pair<String, String?>>, js: Boolean, onLine: ((String) -> Unit)?): String { tried += js; return answer(js) }
            override suspend fun version() = null
            override suspend fun update() = false
        }
        val sessions = object : SessionStore { override fun cookieHeader(url: String) = cookie; override fun clear() {} }
        VideoSiteAdapter("youtube", "YouTube", listOf("youtube.com"), yt, CookieFile(context, sessions), InfoCache(context)).analyze("https://www.youtube.com/watch?v=a")!!.videos[0].qualities[0].height
    }

    /** NOVA_CANLI_OEMBED=1: sitelerin gerçek yanıtları. */
    @Test fun `ad ve kapak hemen gelir`() = runBlocking {
        org.junit.Assume.assumeTrue(System.getenv("NOVA_CANLI_OEMBED") != null)
        val yt = object : YtDlp { override suspend fun run(url: String, args: List<Pair<String, String?>>, js: Boolean, onLine: ((String) -> Unit)?): String = throw AssertionError(); override suspend fun version() = null; override suspend fun update() = false }
        val f = com.nova.downloader.analyzer.PageFetcher(okhttp3.OkHttpClient()); val sessions = object : SessionStore { override fun cookieHeader(url: String): String? = null; override fun clear() {} }
        val all = VideoSiteAdapter.all(yt, CookieFile(context, sessions), InfoCache(context), f, InstagramReader(f))
        for (u in listOf("https://www.youtube.com/watch?v=aqz-KE-bpKQ", "https://youtu.be/dQw4w9WgXcQ", "https://www.tiktok.com/@scout2015/video/6718335390845095173", "https://vimeo.com/76979871", "https://www.dailymotion.com/video/x5kesuj", "https://www.instagram.com/p/Chunk8-jurw/")) {
            val t = System.nanoTime(); val m = all.first { it.priority >= 0 && it.matches(u) }.preview(u)
            println("ONBILGI ${(System.nanoTime() - t) / 1_000_000} ms $u ${m?.title?.take(40)} kapak=${m?.thumbnail != null}")
            assertNotNull(u, m)
        }
    }

    @Test fun `hizli yol yeterse ikinci okuma yapilmaz`() { assertEquals(1080, best { video(1080) }); assertEquals(listOf(false), tried) }
    @Test fun `hizli yol olmazsa tam okunur`() { assertEquals(720, best { js -> if (js) video(720) else throw NovaException(ErrorKind.LOGIN_REQUIRED) }); assertEquals(listOf(false, true), tried) }
    @Test fun `dusuk kalite geldiyse daha iyisi aranir`() {
        assertEquals(1080, best { js -> video(if (js) 1080 else 360) })
        assertEquals(240, best { js -> if (js) throw NovaException(ErrorKind.UNKNOWN) else video(240) })
    }
    @Test fun `oturum acikken dogrudan tam okunur`() { assertEquals(1080, best("a=b") { video(1080) }); assertEquals(listOf(true), tried) }
    @Test fun `ag hatasinda ikinci kez denenmez`() { try { best { throw NovaException(ErrorKind.NETWORK) }; fail() } catch (e: NovaException) { assertEquals(listOf(false), tried) } }
}
