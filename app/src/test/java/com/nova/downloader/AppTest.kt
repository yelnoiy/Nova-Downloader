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
            rule.waitUntil(20_000) { rule.onAllNodesWithText("Ne indirmek istiyorsun?").fetchSemanticsNodes().isNotEmpty() }
            for ((tab, text) in listOf("Video" to "Videoyu bul", "Görsel" to "Görselleri bul", "İndirmeler" to "Kitaplık")) {
                rule.onNode(hasText(tab) and SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.Role, androidx.compose.ui.semantics.Role.Tab)).performClick()
                rule.waitUntil(10_000) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
                scenario.onActivity { it.shot("uygulama-$tab") }
            }
        }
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
