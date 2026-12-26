package com.nova.downloader

import android.net.Uri
import com.nova.downloader.core.MediaKind
import com.nova.downloader.core.NovaSettings
import com.nova.downloader.core.SettingsRepository
import com.nova.downloader.core.Transport
import com.nova.downloader.database.DownloadEntity
import com.nova.downloader.database.DownloadStatus
import com.nova.downloader.database.NovaDatabase
import com.nova.downloader.engine.Published
import com.nova.downloader.engine.Publisher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class VaultTest {
    @get:Rule val tmp = TemporaryFolder()
    private val app = RuntimeEnvironment.getApplication()
    private val db = androidx.room.Room.inMemoryDatabaseBuilder(app, NovaDatabase::class.java).allowMainThreadQueries().build()
    private val dir = File(app.filesDir, Vault.DIR)
    private var stuck = false
    private val publisher = object : Publisher {
        override suspend fun publish(file: File, name: String, kind: MediaKind, folder: String, treeUri: String): Published { val f = File(tmp.newFolder(), name); file.copyTo(f); return Published(Uri.fromFile(f).toString(), name, f.length(), "x") }
        override suspend fun delete(uri: String) = !stuck && File(Uri.parse(uri).path!!).delete()
        override suspend fun exists(uri: String) = File(Uri.parse(uri).path!!).exists()
    }
    private val settings = object : SettingsRepository { override val settings = MutableStateFlow(NovaSettings()); override suspend fun update(transform: (NovaSettings) -> NovaSettings) = Unit }
    private fun vault() = Vault(app, db.downloads(), publisher, settings)
    private suspend fun Vault.until(n: Int) = withTimeout(10_000) { while (items.value.size != n) delay(20) }

    @Before fun clean() { dir.deleteRecursively() }
    @After fun close() = db.close()

    private suspend fun add(name: String, text: String, kind: MediaKind = MediaKind.VIDEO, group: String? = null): DownloadEntity {
        val f = tmp.newFile(name).apply { writeText(text) }
        val e = DownloadEntity(0, "u", "u", name.substringBefore('.'), name, "", kind, Transport.HTTP, status = DownloadStatus.DONE, fileUri = Uri.fromFile(f).toString(), totalBytes = f.length(), finishedAt = 1, groupId = group)
        return e.copy(id = db.downloads().insert(listOf(e)).single())
    }

    @Test fun `kilitlenen dosya disaridan silinir geri cikarilinca ayni doner`() = runBlocking {
        val v = vault(); val d = add("film.mp4", "video"); add("film.tr.srt", "altyazi", MediaKind.FILE, "sub:${d.id}")
        v.lock(listOf(d)).join()
        val i = v.items.value.single(); assertNull(v.message.value); assertNull(v.busy.value)
        assertFalse(File(Uri.parse(d.fileUri).path!!).exists()); assertTrue(db.downloads().observeDone().first().isEmpty())
        assertEquals("video" to "altyazi", v.file(i.file).readText() to v.file(i.subs.single().file).readText())
        val again = vault(); again.until(1); assertEquals(i, again.items.value.single())
        again.release(i).join()
        val rows = db.downloads().observeDone().first(); val main = rows.single { it.kind == MediaKind.VIDEO }
        assertEquals("video", File(Uri.parse(main.fileUri).path!!).readText()); assertEquals("sub:${main.id}", rows.single { it.kind == MediaKind.FILE }.groupId)
        assertTrue(again.items.value.isEmpty()); assertEquals(listOf("liste.json"), dir.list()!!.toList())
    }

    @Test fun `telefondan secilen dosya kitaplikta olmadan kilitlenir`() = runBlocking {
        val v = vault(); val f = tmp.newFile("tatil.jpg").apply { writeText("resim") }
        v.lockPicked(listOf(Uri.fromFile(f))).join()
        val i = v.items.value.single(); assertEquals(MediaKind.IMAGE, i.kind); assertTrue(i.name.endsWith("tatil.jpg")); assertFalse(f.exists()); assertEquals("resim", v.file(i.file).readText())
    }

    @Test fun `ozgun dosya silinemezse kilitlenmis sayilmaz`() = runBlocking {
        val v = vault(); val d = add("a.jpg", "resim", MediaKind.IMAGE); stuck = true
        v.lock(listOf(d)).join()
        assertTrue(v.items.value.isEmpty()); assertTrue(v.message.value!!.startsWith("Özgün dosya silinemediği")); assertTrue(File(Uri.parse(d.fileUri).path!!).exists())
        assertEquals(1, db.downloads().observeDone().first().size); assertEquals(listOf("liste.json"), dir.list()!!.toList())
    }

    @Test fun `olmayan dosya ve bozuk liste veri kaybettirmez`() = runBlocking {
        val v = vault(); val d = add("b.mp3", "ses", MediaKind.AUDIO); val gone = add("yok.mp4", "x"); File(Uri.parse(gone.fileUri).path!!).delete()
        v.lock(listOf(d, gone)).join(); assertEquals("Dosya bulunamadı.", v.message.value); assertEquals(1, v.items.value.size); assertEquals(1, db.downloads().observeDone().first().size)
        File(dir, "liste.json").writeText("{bozuk"); File(dir, "yarim.mp4.yeni").writeText("x")
        val again = vault(); again.until(1); val i = again.items.value.single()
        assertEquals(MediaKind.AUDIO, i.kind); assertTrue(i.name.endsWith(".mp3")); assertEquals("ses", again.file(i.file).readText()); assertFalse(File(dir, "yarim.mp4.yeni").exists())
        again.delete(i).join(); assertFalse(again.file(i.file).exists()); assertTrue(again.items.value.isEmpty())
    }
}
