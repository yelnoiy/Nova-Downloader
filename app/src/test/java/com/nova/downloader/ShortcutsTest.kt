package com.nova.downloader

import android.app.PendingIntent
import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.nova.downloader.core.*
import com.nova.downloader.engine.LiveProgress
import com.nova.downloader.engine.Tray
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = android.app.Application::class, qualifiers = "w400dp-h800dp-xhdpi")
class ShortcutsTest {
    private val app = ApplicationProvider.getApplicationContext<android.app.Application>()

    private fun draw(name: String, s: WidgetState, w: Int = 640, h: Int = 260): View {
        val v = HomeWidget.views(app, s).apply(app, FrameLayout(app))
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY)); v.layout(0, 0, w, h)
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); v.draw(Canvas(b))
        File("build/ekranlar/$name.png").apply { parentFile!!.mkdirs() }.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return v
    }

    @Test fun `widget cizilir ve dugmesi panoyu okuyan pencereyi acar`() {
        val idle = draw("widget-bos", WidgetState())
        assertEquals(WidgetState.IDLE, idle.findViewById<TextView>(R.id.durum).text); assertEquals(View.GONE, idle.findViewById<View>(R.id.ilerleme).visibility)
        val busy = draw("widget-dolu", WidgetState("2 dosya iniyor · %45", 45, Accent.DENIZ)); draw("widget-kucuk", WidgetState("2 dosya iniyor", -1, Accent.KEHRIBAR), 360, 204)
        assertEquals(View.VISIBLE, busy.findViewById<View>(R.id.ilerleme).visibility)
        idle.findViewById<View>(R.id.dugme).performClick()
        assertEquals(PasteActivity::class.java.name, shadowOf(app).nextStartedActivity.component!!.className)
    }

    @Test fun `widget durumu`() {
        fun of(live: Map<Long, LiveProgress>, tray: Tray? = null, waiting: Int = 0) = WidgetState.of(live, tray, waiting, Accent.NAR, ThemeMode.DARK).let { it.text to it.progress }
        assertEquals("2 dosya iniyor · %50" to 50, of(mapOf(1L to LiveProgress(25, 100), 2L to LiveProgress(75, 100))))
        assertEquals("1 dosya iniyor" to -1, of(mapOf(1L to LiveProgress(0, -1))))
        assertEquals("1 dosya dönüştürülüyor · %40" to 40, of(mapOf(1L to LiveProgress(400, 1000, ratio = true))))
        assertEquals("Bekleyen 3 dosya var" to null, of(emptyMap(), waiting = 3)); assertEquals(WidgetState.IDLE to null, of(emptyMap()))
        // Biten indirmeden sonra eski yüzde ekranda kalmaz.
        assertEquals("İndirildi" to null, of(emptyMap(), Tray(emptySet(), done = 1)))
    }

    @Test fun `bildirim paneli dugmesi`() {
        val tile = Robolectric.setupService(PasteTile::class.java)
        // Sistemin panel hizmeti burada yok; yerine isteği yakalayan bir vekil konur.
        val type = Class.forName("android.service.quicksettings.IQSService"); var asked: PendingIntent? = null
        val fake = java.lang.reflect.Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, m, a -> if (m.name == "startActivity") asked = a.last() as PendingIntent; if (m.returnType == Boolean::class.javaPrimitiveType) false else null }
        android.service.quicksettings.TileService::class.java.getDeclaredField("mService").apply { isAccessible = true }.set(tile, fake)
        tile.onClick()
        val sent = shadowOf(asked!!).savedIntent
        assertEquals(PasteActivity::class.java.name, sent.component!!.className)
    }
}
