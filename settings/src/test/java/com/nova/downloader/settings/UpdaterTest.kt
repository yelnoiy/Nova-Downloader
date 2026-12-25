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
    private val old = ByteArray(200_000) { (it * 7 + it / 999).toByte() }
    private val fresh = old.copyOf().also { it[5] = 9; it[150_000] = 1 } + ByteArray(3000) { (it * it).toByte() }
    private fun hash(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }
    private val asked = mutableListOf<String>()
    private fun patched(patch: ByteArray, from: Int = old.size): Updater {
        val base = java.io.File(context.filesDir, "kurulu.apk").apply { writeBytes(old) }
        val j = """{"versionCode":2,"versionName":"1.1","files":{"a":{"file":"Z-2.apk","size":${fresh.size},"sha256":"${hash(fresh)}","patches":{"1":{"file":"Z-2-1.yama","size":${patch.size},"sha256":"${hash(patch)}","from":$from}}}}}"""
        server.dispatcher = object : Dispatcher() { override fun dispatch(request: RecordedRequest): MockResponse { asked += request.path!!; return MockResponse().setBody(when { request.path == "/surum.json" -> Buffer().writeUtf8(j); request.path!!.endsWith(".yama") -> Buffer().write(patch); else -> Buffer().write(fresh) }) } }
        return Updater(context, UpdateConfig(server.url("/").toString(), 1, "1.0", listOf("a"), base))
    }

    @Test fun `kucuk guncelleme kurulu dosyayla birlesir`() = runBlocking {
        val patch = com.nova.downloader.patch.PatchBuilder(old, fresh).build(); val u = patched(patch); val info = u.check()!!
        assertEquals(patch.size.toLong(), info.downloadSize); assertTrue(patch.size < 5000)
        assertArrayEquals(fresh, u.download(info) {}.readBytes()); assertEquals(listOf("/surum.json", "/Z-2-1.yama"), asked)
    }
    @Test fun `kucuk guncelleme olmazsa tam dosya sorularak iner`() = runBlocking {
        val u = patched(com.nova.downloader.patch.PatchBuilder(ByteArray(300_000) { (it * 7 + it / 999).toByte() }, fresh).build().also { it[it.size - 1] = (it.last() + 1).toByte(); it[60] = 0 })
        val center = UpdateCenter(u); suspend fun until(ok: (UpdateState) -> Boolean) = kotlinx.coroutines.withTimeout(10_000) { center.state.first(ok) }
        center.check(false); until { it is UpdateState.Available }; center.download()
        val a = until { it is UpdateState.Available && it.note != null } as UpdateState.Available
        assertEquals(fresh.size.toLong(), a.info.downloadSize); assertFalse("/Z-2.apk" in asked)
        center.download(); assertArrayEquals(fresh, (until { it is UpdateState.Ready } as UpdateState.Ready).file.readBytes())
        assertNull(patched(ByteArray(9), from = 5).check()!!.patch)
    }
    @Test fun `ayarlar kalici`() = runBlocking {
        val s = DataStoreSettings(context); assertEquals(NovaSettings(), s.settings.first())
        s.update { it.copy(maxConcurrent = 99, theme = ThemeMode.LIGHT, speedLimit = 5, folderUri = "a", imageFolderUri = "b", imageFolderLabel = "X", search = SearchEngine.YANDEX) }
        s.settings.first().let { assertEquals(10, it.maxConcurrent); assertEquals(ThemeMode.LIGHT, it.theme); assertEquals(5L, it.speedLimit); assertEquals(SearchEngine.YANDEX, it.search); assertEquals(listOf("a", "b", "X"), listOf(it.folderUri, it.imageFolderUri, it.imageFolderLabel)) }
    }
}
