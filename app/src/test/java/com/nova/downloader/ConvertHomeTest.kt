package com.nova.downloader

import android.app.Activity
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.semantics.SemanticsActions
import com.nova.downloader.core.MediaKind
import com.nova.downloader.core.Transport
import com.nova.downloader.database.DownloadDao
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.*
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer
import java.time.Duration

/** Ana sayfadaki "Dönüştür": dosya seçtirir, seçenekleri gösterir, sonucu kuyruğa koyar. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = NovaApp::class, qualifiers = "w400dp-h860dp-xhdpi")
class ConvertHomeTest {
    private val app get() = RuntimeEnvironment.getApplication() as NovaApp
    @After fun stop() { app.manager.tray.value?.let(app.manager::dismissTray); ShadowChoreographer.setPaused(false) }

    @Test fun `ana sayfadan donusturulur`() {
        val c = Robolectric.buildActivity(MainActivity::class.java).create().start().resume().visible(); idle()
        ShadowChoreographer.setPaused(true); ShadowChoreographer.setFrameDelay(Duration.ofMillis(16)); c.windowFocusChanged(true)
        val a = c.get(); a.waitFor("Video ara"); a.waitFor("Dönüştür"); a.shot("ana-donustur")
        a.tap("Dönüştür")
        val asked = Shadows.shadowOf(a).nextStartedActivityForResult
        assertEquals(Intent.ACTION_OPEN_DOCUMENT, asked.intent.action); assertEquals(listOf("video/*", "audio/*"), asked.intent.getStringArrayExtra(Intent.EXTRA_MIME_TYPES)!!.toList())
        val file = Uri.parse("content://ornek/tatil")
        Shadows.shadowOf(a).receiveResult(asked.intent, Activity.RESULT_OK, Intent().setData(file))
        a.waitFor("Asıl dosya yerinde kalır", true)
        a.waitFor("MP3 yap", true).config[SemanticsActions.OnClick].action!!()
        val dao = app.manager.javaClass.getDeclaredField("dao").apply { isAccessible = true }.get(app.manager) as DownloadDao
        until({ "dönüştürme kuyruğa girmeli" }) { runBlocking { dao.observeActive().first() }.isNotEmpty() }
        val d = runBlocking { dao.observeActive().first() }.single()
        assertEquals(Transport.CONVERT, d.transport); assertEquals(MediaKind.AUDIO, d.kind); assertEquals(file.toString(), d.url)
        c.pause().stop().destroy()
    }
}
