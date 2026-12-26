package com.nova.downloader

import android.content.Intent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Gerçek uygulamayı (Hilt, Room, gezinme) uçtan uca açar. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = NovaApp::class, qualifiers = "w400dp-h860dp-xhdpi")
class AppTest {
    @get:Rule val rule = createEmptyComposeRule()

    @Test fun `uygulama acilir ve sekmeler gezilir`() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            rule.waitUntil(20_000) { rule.onAllNodesWithText("Zembile ne koyalım?").fetchSemanticsNodes().isNotEmpty() }
            for ((tab, text) in listOf("Video ara" to "Videoyu bul", "Ana Sayfa" to "Zembile ne koyalım?", "Görsel ara" to "Görselleri bul", "İndirmeler" to "Kitaplık", "Ayarlar" to "Aynı anda indirme")) {
                if (tab.endsWith(" ara")) rule.onNodeWithText(tab).performClick() else tab(tab)
                rule.waitUntil(10_000) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
                lateinit var a: MainActivity; scenario.onActivity { a = it }; rule.waitForIdle(); a.glassShot("uygulama-$tab") { rule.runOnUiThread(it) }
            }
        }
    }

    private fun waitText(t: String) = rule.waitUntil(20_000) { rule.onAllNodesWithText(t).fetchSemanticsNodes().isNotEmpty() }
    private fun tab(t: String) = rule.onNode(hasText(t) and SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.Role, androidx.compose.ui.semantics.Role.Tab)).performClick()
    private fun web(v: android.view.View): android.webkit.WebView? = v as? android.webkit.WebView ?: (v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { web(g.getChildAt(it)) } }

    @Test fun `diger sekmeden ana sayfaya donulur`() {
        ActivityScenario.launch(MainActivity::class.java).use { waitText("Zembile ne koyalım?"); rule.onNodeWithText("Video ara").performClick(); waitText("Videoyu bul"); tab("Ana Sayfa"); waitText("Zembile ne koyalım?") }
    }

    @Test fun `kilitli klasorden cikinca yeniden kilitlenir`() {
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            waitText("Zembile ne koyalım?"); tab("İndirmeler"); waitText("Kitaplık"); rule.onNodeWithContentDescription("Kilitli klasör").performClick(); waitText("Kilidi aç")
            lateinit var a: MainActivity; s.onActivity { a = it }
            val vault = androidx.lifecycle.ViewModelProvider(a)[MainViewModel::class.java].vault
            fun secure() = a.window.attributes.flags and android.view.WindowManager.LayoutParams.FLAG_SECURE != 0
            Assert.assertTrue(secure()); vault.open.value = true; waitText("Klasör boş")
            tab("Ana Sayfa"); waitText("Zembile ne koyalım?"); rule.waitForIdle(); Assert.assertFalse(vault.open.value); Assert.assertFalse(secure())
            tab("İndirmeler"); rule.waitForIdle(); rule.onAllNodesWithText("Klasör boş").assertCountEquals(0)
        }
    }

    @Test fun `klavye acilinca yazi alani arkada kalmaz`() {
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            waitText("Zembile ne koyalım?"); tab("Ayarlar"); waitText("Aynı anda indirme")
            fun keyboard(px: Int) { s.onActivity { a -> a.window.decorView.dispatchApplyWindowInsets(android.view.WindowInsets.Builder().setInsets(android.view.WindowInsets.Type.ime(), android.graphics.Insets.of(0, 0, 0, px)).setVisible(android.view.WindowInsets.Type.ime(), px > 0).build()) }; rule.waitForIdle() }
            val list = rule.onAllNodes(hasScrollToNodeAction()).onFirst(); val whole = list.fetchSemanticsNode().boundsInRoot.bottom
            keyboard(700); Assert.assertEquals(whole - 700, list.fetchSemanticsNode().boundsInRoot.bottom, 2f); rule.onAllNodesWithText("Ana Sayfa").assertCountEquals(0)
            keyboard(0); Assert.assertEquals(whole, list.fetchSemanticsNode().boundsInRoot.bottom, 2f); rule.onNodeWithText("Ana Sayfa").assertIsDisplayed()
        }
    }

    @Test fun `acik temada cam`() {
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            waitText("Zembile ne koyalım?"); tab("Ayarlar"); waitText("Aynı anda indirme")
            rule.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasText("Açık")); rule.onNodeWithText("Açık").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick); rule.waitForIdle()
            lateinit var a: MainActivity; s.onActivity { a = it }; a.glassShot("uygulama-acik") { rule.runOnUiThread(it) }
            rule.onNodeWithText("Koyu").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick); rule.waitForIdle()
        }
    }

    @Test fun `toplu bolum acikken kopyalanan baglanti eklenir`() {
        val c = ApplicationProvider.getApplicationContext<android.app.Application>().getSystemService(android.content.ClipboardManager::class.java)
        fun copy(t: String) = c.setPrimaryClip(android.content.ClipData.newPlainText("", t))
        copy("https://127.0.0.1:1/once")
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            fun back() { s.onActivity { it.window.decorView.dispatchWindowFocusChanged(false) }; rule.waitForIdle(); s.onActivity { it.window.decorView.dispatchWindowFocusChanged(true) }; rule.waitForIdle() }
            waitText("Zembile ne koyalım?"); back(); waitText("Panoda: 127.0.0.1"); rule.onNodeWithText("Toplu link").performClick(); rule.waitForIdle()
            rule.onAllNodesWithText("127.0.0.1:1/once").assertCountEquals(0)
            copy("https://127.0.0.1:1/sonra"); back(); waitText("127.0.0.1:1/sonra")
            rule.onAllNodesWithText("127.0.0.1:1/once").assertCountEquals(0)
        }
    }

    @Test fun `tarayicidan analiz edince tarayici kapanir`() {
        val server = MockWebServer().apply { repeat(8) { enqueue(MockResponse().setResponseCode(404)) }; start() }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            waitText("Zembile ne koyalım?"); rule.onNodeWithText("Tarayıcı").performClick(); waitText("Medyayı bul"); rule.waitForIdle()
            scenario.onActivity { it.shot("tarayici") }
            scenario.onActivity {
                val w = web(it.window.decorView)!!
                println("BOYUT ${w.width}x${w.height} ${w.layoutParams.width}x${w.layoutParams.height}")
                org.robolectric.Shadows.shadowOf(w).downloadListener.onDownloadStart(server.url("/x.zip").toString(), "", "", "", 1)
            }
            waitText("Zembile ne koyalım?"); rule.waitForIdle()
            rule.onAllNodesWithText("Medyayı bul").assertCountEquals(0)
        }
        server.shutdown()
    }

    @Test fun `paylasilan baglanti dogru bolumde acilir`() {
        val server = MockWebServer().apply { repeat(6) { enqueue(MockResponse().setHeader("Content-Type", "video/mp4").setBody("x".repeat(2000))) }; start() }
        val intent = Intent(ApplicationProvider.getApplicationContext(), MainActivity::class.java).setAction(Intent.ACTION_SEND).putExtra(Intent.EXTRA_TEXT, "Bak: ${server.url("/tatil.mp4")}")
        ActivityScenario.launch<MainActivity>(intent).use {
            rule.waitUntil(20_000) { rule.onAllNodesWithText("Kalite seç").fetchSemanticsNodes().isNotEmpty() }
            rule.onNodeWithText("tatil").assertExists()
        }
        server.shutdown()
    }
}
