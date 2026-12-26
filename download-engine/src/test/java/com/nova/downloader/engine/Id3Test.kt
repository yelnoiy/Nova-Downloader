package com.nova.downloader.engine

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = android.app.Application::class)
class Id3Test {
    @get:Rule val tmp = TemporaryFolder()
    private val sound = ByteArray(5000) { (it * 7).toByte() }.also { it[0] = -1; it[1] = -5 }

    @Test fun `etiket yazilir ses degismez kapak inmezse dosya kalir`() = runBlocking {
        val server = MockWebServer().apply {
            val b = Bitmap.createBitmap(1280, 720, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
            enqueue(MockResponse().setBody(Buffer().write(ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()))); enqueue(MockResponse().setResponseCode(404)); start()
        }
        // NOVA_MP3: gerçek bir dosya verilirse o etiketlenip build altına konur.
        val real = System.getenv("NOVA_MP3")
        val f = tmp.newFile("a.mp3").apply { writeBytes(if (real != null) File(real).readBytes() else sound) }; val before = f.readBytes()
        val t = AudioTagger(OkHttpClient())
        t.tag(f, "Gülşen – Şarkı", "Sanatçı Ğİ", server.url("/k.webp").toString(), emptyMap())
        val b = f.readBytes(); assertEquals("ID3", String(b, 0, 3)); assertTrue(b.size > before.size + 200)
        val size = (6..9).fold(0) { n, i -> n shl 7 or b[i].toInt() }
        if (real == null) assertArrayEquals(before, b.copyOfRange(10 + size, b.size)) else f.copyTo(File("build/etiketli.mp3"), true)
        val text = String(b, 10, size, Charsets.ISO_8859_1); val at = text.indexOf("image/jpeg") + 13
        val cover = BitmapFactory.decodeByteArray(b, 10 + at, size - at); assertEquals(720 to 720, cover.width to cover.height)
        assertTrue("Gülşen – Şarkı".toByteArray(Charsets.UTF_16LE).toString(Charsets.ISO_8859_1) in text)
        // İkinci yazım eski etiketi değiştirir, üstüne eklemez.
        t.tag(f, "B", null, server.url("/yok").toString(), emptyMap())
        val c = f.readBytes(); assertEquals(1, String(c, Charsets.ISO_8859_1).split("TIT2").size - 1); assertFalse("APIC" in String(c, Charsets.ISO_8859_1))
        assertFalse(File(f.path + ".etiket").exists()); server.shutdown()
    }
}
