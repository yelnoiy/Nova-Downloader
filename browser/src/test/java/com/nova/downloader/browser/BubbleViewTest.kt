package com.nova.downloader.browser

import android.app.Application
import android.os.Looper
import android.view.MotionEvent
import android.view.WindowManager
import androidx.test.core.app.ApplicationProvider
import com.nova.downloader.analyzer.BasketState
import com.nova.downloader.analyzer.Collected
import com.nova.downloader.core.ImageItem
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class BubbleViewTest {
    private var taps = 0
    private var holds = 0
    private val view = BubbleView(ApplicationProvider.getApplicationContext(), { taps++ }, { holds++ })
    private val at get() = view.layoutParams as WindowManager.LayoutParams
    private fun touch(action: Int, x: Float, y: Float) = MotionEvent.obtain(0, 0, action, x, y, 0).let { view.onTouchEvent(it); it.recycle() }
    private fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    @Test fun `dokunma surukleme ve basili tutma ayrilir`() {
        view.attach()
        touch(MotionEvent.ACTION_DOWN, 300f, 300f); touch(MotionEvent.ACTION_UP, 301f, 300f); assertEquals(1, taps)
        val y = at.y
        touch(MotionEvent.ACTION_DOWN, 300f, 300f); touch(MotionEvent.ACTION_MOVE, 20f, 350f); touch(MotionEvent.ACTION_UP, 20f, 350f); pass(1000)
        assertEquals(1, taps); assertEquals(0, holds); assertEquals(0, at.x); assertEquals(y + 50, at.y)
        touch(MotionEvent.ACTION_DOWN, 10f, 300f); pass(1000); touch(MotionEvent.ACTION_UP, 10f, 300f); assertEquals(1, taps); assertEquals(1, holds)
        view.detach()
    }

    @Test fun `sonucu kisa sure gosterip sayiya doner`() {
        view.attach()
        val items = List(12) { ImageItem("https://i/$it") }
        view.show(BasketState(items = items.take(3))); assertEquals("3", view.text)
        val done = BasketState(items = items, last = Collected("https://a", 9)); view.show(done); assertEquals("+9", view.text)
        view.show(done.copy(busy = 1)); assertEquals("+9", view.text)
        pass(3000); assertEquals("12", view.text)
        view.show(done.copy(last = Collected("https://a", 0, "hata"))); assertEquals("!", view.text)
    }

    /** Betiğin kendisi gerçek Chrome'da ayrıca denenir; dosya o deneme için yazılır. */
    @Test fun `sayfadan gelen ogeler gorsele cevrilir`() {
        File("build/toplayici.js").writeText(MediaSniffer.newImages(1))
        val l = MediaSniffer.collected("<a href=\"https://b.com/buyuk.jpg\"><img src=\"/k.jpg\" width=\"150\"></a>\n<img src=\"/k2.jpg\" srcset=\"/k2.jpg 1x, /o2.jpg 2x\" width=\"300\">", "https://a.com/g/")
        assertEquals(listOf("https://b.com/buyuk.jpg", "https://a.com/o2.jpg"), l.map { it.url }); assertNull(l[1].width)
        assertTrue(MediaSniffer.collected("", "https://a.com").isEmpty())
    }
}
