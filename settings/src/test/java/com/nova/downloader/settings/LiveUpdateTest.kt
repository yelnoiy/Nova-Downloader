package com.nova.downloader.settings

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.*
import okio.Buffer
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Yayın betiğinin ürettiği gerçek dosyalarla güncelleyiciyi dener.
 * NOVA_ESKI: <sürüm kodu>_<işlemci>.apk dosyalarının klasörü; verilirse küçük güncelleme de bu eski sürümlerden denenir.
 * NOVA_DIST: dist/<sürüm> klasörü (yerel sunucudan). NOVA_CANLI: yayımlanmış adres. İkisi de yoksa atlanır.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class LiveUpdateTest {
    private fun verify(url: String) = runBlocking {
        val context: Context = ApplicationProvider.getApplicationContext()
        for (abi in listOf("arm64-v8a", "armeabi-v7a")) {
            val info = Updater(context, UpdateConfig(url, 0, "0", listOf(abi))).check()!!
            assertTrue(abi in info.file)
            assertEquals(info.size, Updater(context, UpdateConfig(url, 0, "0", listOf(abi))).download(info) {}.length())
            assertNull(Updater(context, UpdateConfig(url, info.versionCode, "0", listOf(abi))).check())
        }
        for (old in System.getenv("NOVA_ESKI")?.let(::File)?.listFiles().orEmpty().filter { it.extension == "apk" }) {
            val (code, abi) = old.nameWithoutExtension.split('_', limit = 2)
            val updater = Updater(context, UpdateConfig(url, code.toInt(), "0", listOf(abi), old))
            val info = updater.check()!!
            assertNotNull("$old için yama yok", info.patch)
            val file = updater.download(info) {}
            assertEquals(info.size, file.length()); println("YAMA $code $abi ${info.downloadSize} / ${info.size}")
        }
    }
    @Test fun `hazirlanan dosyalar`() {
        val dir = System.getenv("NOVA_DIST")?.let(::File); assumeTrue(dir != null)
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() { override fun dispatch(request: RecordedRequest) = MockResponse().setBody(Buffer().readFrom(File(dir, request.path!!.substringAfterLast('/')).inputStream())) }
        try { verify(server.url("/").toString()) } finally { server.shutdown() }
    }
    @Test fun `yayimlanan surum`() { val url = System.getenv("NOVA_CANLI"); assumeTrue(url != null); verify(url!!) }
}
