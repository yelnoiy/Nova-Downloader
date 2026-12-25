package com.nova.downloader

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import com.nova.downloader.browser.BubbleService
import com.nova.downloader.browser.CollectActivity
import org.junit.Assert.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSettings

/** Baloncuk servisi ve saydam pencere, uygulamanın gerçek bağımlılıklarıyla. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = NovaApp::class, qualifiers = "w400dp-h860dp-xhdpi")
class CollectTest {
    @get:Rule val rule = createEmptyComposeRule()
    private val app get() = RuntimeEnvironment.getApplication()
    private fun open(i: Intent, focus: Boolean = false) = Robolectric.buildActivity(CollectActivity::class.java, i).setup().also { if (focus) it.get().onWindowFocusChanged(true) }
    private fun copy(text: String) = app.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("", text))

    @Test fun `baloncuga dokununca kopyalanan baglanti toplanir ikincide liste acilir`() {
        copy("bak https://127.0.0.1:1/galeri")
        val a = open(Intent(app, CollectActivity::class.java), true).get()
        assertEquals("https://127.0.0.1:1/galeri", a.basket.lastLink); assertTrue(a.isFinishing)
        assertFalse(open(Intent(app, CollectActivity::class.java), true).get().isFinishing)
    }

    @Test fun `paylasilan baglanti toplanir baglantisiz metin reddedilir`() {
        fun send(t: String) = Intent(app, CollectActivity::class.java).setAction(Intent.ACTION_SEND).putExtra(Intent.EXTRA_TEXT, t)
        assertTrue(open(send("merhaba")).get().isFinishing)
        // İzin yokken pencere açık kalır ki arama yarıda kesilmesin.
        ShadowSettings.setCanDrawOverlays(false)
        open(send("https://127.0.0.1:1/a")).get().let { assertFalse(it.isFinishing); assertEquals("https://127.0.0.1:1/a", it.basket.lastLink) }
        ShadowSettings.setCanDrawOverlays(true)
        assertTrue(open(send("https://127.0.0.1:1/b")).get().isFinishing)
        assertEquals(BubbleService::class.java.name, shadowOf(app).nextStartedService.component!!.className)
    }

    @Test fun `paylasim penceresinde izin istenir`() {
        ShadowSettings.setCanDrawOverlays(false); rule.mainClock.autoAdvance = false
        val a = open(Intent(app, CollectActivity::class.java).putExtra(CollectActivity.MENU, true)).get()
        a.basket.turn(true); androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications(); rule.mainClock.advanceTimeBy(600)
        rule.onNodeWithText("İzin ver").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        assertEquals(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION, shadowOf(a).nextStartedActivity.action)
    }

    @Test fun `servis baloncugu acar ve kapatir`() {
        val c = Robolectric.buildService(BubbleService::class.java).create(); val s = c.get()
        s.basket.state.value.let { assertTrue(it.on); assertTrue(it.bubble) }
        assertNotNull(shadowOf(s).lastForegroundNotification)
        s.onStartCommand(Intent().setAction("kapat"), 0, 1)
        assertFalse(s.basket.state.value.on); assertTrue(shadowOf(s).isStoppedBySelf)
        c.destroy(); assertFalse(s.basket.state.value.bubble)
    }
}
