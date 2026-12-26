package com.nova.downloader.ui

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Shader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class LensTest {
    /** Mercek derlenmezse cam sessizce yalnızca bulanıklığa döner; burada yakalanır. Ortası düz kalmalı, kenarı bükülmeli. */
    @Test fun `mercek kenarda buker ortada dokunmaz`() {
        val w = 760; val h = 140
        val stripes = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { b ->
            val c = Canvas(b); c.drawColor(Color.DKGRAY); val p = Paint().apply { color = Color.WHITE }
            for (x in 0 until w step 40) c.drawRect(x.toFloat(), 0f, x + 6f, h.toFloat(), p); for (y in 0 until h step 20) c.drawRect(0f, y.toFloat(), w.toFloat(), y + 3f, p)
        }
        // Test motoru Android 12 yazımını bekler; telefondaki "content.eval(x)" orada "sample(content, x)" idi.
        // Ayrıca verilen sayıları gölgelendiriciye iletmez; aynı sayılar metne yazılır.
        val source = listOf("float2 box" to "float2($w.0, $h.0)", "float radius" to "70.0", "float edge" to "${EDGE * 2}", "float bend" to "${BEND * 2}")
            .fold(LENS.replace("content.eval(", "sample(content, ")) { t, (name, value) -> check("uniform $name;" in t); t.replace("uniform $name;", "const $name = $value;") }
        val s = android.graphics.RuntimeShader(source)
        s.setInputShader("content", BitmapShader(stripes, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP))
        val out = hardware(w, h) { it.drawRoundRect(0f, 0f, w.toFloat(), h.toFloat(), 70f, 70f, Paint().apply { shader = s }) }
        File("build/mercek.png").outputStream().use { out.compress(Bitmap.CompressFormat.PNG, 100, it) }
        assertEquals(stripes.getPixel(w / 2 + 10, h / 2), out.getPixel(w / 2 + 10, h / 2))
        assertTrue((0 until h).count { stripes.getPixel(12, it) != out.getPixel(12, it) } > 10)
    }

    /** Gölgelendirici yalnızca donanım tuvalinde çizilir. */
    private fun hardware(w: Int, h: Int, draw: (android.graphics.RecordingCanvas) -> Unit): Bitmap {
        val node = android.graphics.RenderNode("mercek").apply { setPosition(0, 0, w, h); draw(beginRecording()); endRecording() }
        return android.media.ImageReader.newInstance(w, h, android.graphics.PixelFormat.RGBA_8888, 1).use { reader ->
            val r = android.graphics.HardwareRenderer().apply { setSurface(reader.surface); setContentRoot(node) }
            r.createRenderRequest().setWaitForPresent(true).syncAndDraw()
            val plane = reader.acquireNextImage().planes[0]
            val b = Bitmap.createBitmap(plane.rowStride / plane.pixelStride, h, Bitmap.Config.ARGB_8888).apply { copyPixelsFromBuffer(plane.buffer) }
            r.destroy(); Bitmap.createBitmap(b, 0, 0, w, h)
        }
    }
}
