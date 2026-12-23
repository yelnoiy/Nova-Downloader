package com.nova.downloader.settings

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.nova.downloader.core.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.*
import okio.Buffer
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.security.MessageDigest

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class UpdaterTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val server = MockWebServer()
    private val apk = ByteArray(200_000) { it.toByte() }
    private val sha = MessageDigest.getInstance("SHA-256").digest(apk).joinToString("") { "%02x".format(it) }
    private fun json(sha: String = this.sha, file: String = "NOVA-2.apk") = """{"versionCode":2,"versionName":"1.1","notes":"n","files":{"arm64-v8a":{"file":"$file","size":${apk.size},"sha256":"$sha"}}}"""
    private fun updater(code: Int = 1, abi: String = "arm64-v8a") = Updater(context, UpdateConfig(server.url("/").toString(), code, "1.0", listOf(abi)))
    private fun serve(json: String) { server.dispatcher = object : Dispatcher() { override fun dispatch(request: RecordedRequest) = if (request.path == "/surum.json") MockResponse().setBody(json) else MockResponse().setBody(Buffer().write(apk)) } }
    @After fun stop() = server.shutdown()

    @Test fun `yeni surum bulunur ve dogrulanarak iner`() = runBlocking {
        serve(json()); val info = updater().check()!!
        assertEquals("1.1", info.versionName); assertArrayEquals(apk, updater().download(info) {}.readBytes())
        assertNull(updater(2).check())
    }
    @Test fun `bozuk dosya ve kotu ad reddedilir`() = runBlocking {
        serve(json("0".repeat(64))); val info = updater().check()!!
        try { updater().download(info) {}; fail() } catch (_: IOException) {}
        serve(json(file = "../x.apk")); try { updater().check(); fail() } catch (_: IOException) {}
        serve(json()); try { updater(abi = "mips").check(); fail() } catch (_: IOException) {}
    }
    @Test fun `ayarlar kalici`() = runBlocking {
        val s = DataStoreSettings(context); assertEquals(NovaSettings(), s.settings.first())
        s.update { it.copy(maxConcurrent = 99, theme = ThemeMode.LIGHT, speedLimit = 5) }
        s.settings.first().let { assertEquals(10, it.maxConcurrent); assertEquals(ThemeMode.LIGHT, it.theme); assertEquals(5L, it.speedLimit) }
    }
}
