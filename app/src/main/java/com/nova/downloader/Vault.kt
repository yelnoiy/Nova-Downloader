package com.nova.downloader

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.nova.downloader.core.ErrorKind
import com.nova.downloader.core.FileTypes
import com.nova.downloader.core.MediaKind
import com.nova.downloader.core.NovaException
import com.nova.downloader.core.SettingsRepository
import com.nova.downloader.core.Transport
import com.nova.downloader.database.DownloadDao
import com.nova.downloader.database.DownloadEntity
import com.nova.downloader.database.DownloadStatus
import com.nova.downloader.engine.Publisher
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

data class VaultSub(val file: String, val name: String)
data class VaultItem(val file: String, val name: String, val title: String, val kind: MediaKind, val size: Long, val folder: String = "", val platform: String = "", val quality: String? = null, val thumbnail: String? = null, val subs: List<VaultSub> = emptyList())

/**
 * Kilitli klasör. Dosyalar uygulamanın kendi alanında durur; galeri, dosya yöneticisi ve diğer uygulamalar oraya erişemez.
 * Uygulama kaldırılınca Android bu alanı da siler.
 */
@Singleton
class Vault @Inject constructor(@ApplicationContext private val context: Context, private val dao: DownloadDao, private val publisher: Publisher, private val settings: SettingsRepository) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val gate = Mutex()
    private val dir = File(context.filesDir, DIR)
    private val index = File(dir, "liste.json")
    private val _items = MutableStateFlow<List<VaultItem>>(emptyList())
    val items: StateFlow<List<VaultItem>> = _items
    /** Kimlik doğrulandıysa true; uygulama arka plana geçince yeniden kilitlenir. */
    val open = MutableStateFlow(false)
    /** Süren taşımayı anlatır. */
    val busy = MutableStateFlow<String?>(null)
    val message = MutableStateFlow<String?>(null)
    private val loaded = scope.launch { _items.value = load() }

    fun file(name: String) = File(dir, name)

    /** Taşıma ekrandan çıkılsa da sürer. */
    fun lock(all: List<DownloadEntity>): Job = work { all.forEachIndexed { i, d -> busy.value = if (all.size > 1) "Kilitleniyor: ${i + 1}/${all.size}" else "Kilitleniyor"; lockOne(d) } }
    /** Kitaplıkta olmayan, telefonun dosya seçicisinden gelen dosyalar. */
    fun lockPicked(uris: List<Uri>): Job = scope.launch {
        lock(uris.map { u ->
            val name = runCatching { context.contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } }.getOrNull() ?: u.lastPathSegment?.substringAfterLast('/') ?: "Dosya"
            DownloadEntity(0, "", "", name.substringBeforeLast('.'), name, kind = FileTypes.kindOf(FileTypes.extOf(name)), transport = Transport.HTTP, fileUri = u.toString())
        }).join()
    }
    fun release(i: VaultItem): Job = work { busy.value = "Kitaplığa taşınıyor"; releaseOne(i) }
    fun delete(i: VaultItem): Job = work { save(_items.value - i); (i.subs.map { it.file } + i.file).forEach { file(it).delete() } }

    private fun work(block: suspend () -> Unit) = scope.launch {
        loaded.join()
        gate.withLock {
            try { block() } catch (e: NovaException) { message.value = e.message } catch (e: IOException) { message.value = ErrorKind.STORAGE.message } catch (e: SecurityException) { message.value = ErrorKind.STORAGE.message } finally { busy.value = null }
        }
    }

    /** Önce kopyalanır ve denetlenir, sonra özgün dosya silinir. Silinemezse kilitlenmiş sayılmaz. */
    private suspend fun lockOne(d: DownloadEntity) {
        val uri = d.fileUri ?: throw NovaException(ErrorKind.STORAGE, "Dosya bulunamadı.")
        val subs = if (d.id == 0L) emptyList() else dao.group("sub:${d.id}")
        val made = mutableListOf<File>()
        val main: VaultItem
        try {
            val f = copyIn(uri, d.fileName).also { made += it }
            val copied = subs.mapNotNull { s -> s.fileUri?.let { u -> runCatching { copyIn(u, s.fileName) }.getOrNull()?.also { made += it }?.let { s to VaultSub(it.name, s.fileName) } } }
            main = VaultItem(f.name, d.fileName, d.title, d.kind, f.length(), d.folder, d.platform, d.quality, d.thumbnail, copied.map { it.second })
            save(listOf(main) + _items.value)
            if (!publisher.delete(uri) && publisher.exists(uri)) {
                save(_items.value - main)
                throw NovaException(ErrorKind.STORAGE, "Özgün dosya silinemediği için kilitlenmedi. Klasör izni kaldırılmış olabilir.")
            }
            copied.forEach { (s, _) -> publisher.delete(s.fileUri!!) }
            dao.delete(listOf(d.id) + copied.map { it.first.id })
        } catch (e: Throwable) {
            if (made.none { f -> _items.value.any { it.file == f.name } }) made.forEach { it.delete() }
            throw e
        }
    }

    private fun copyIn(uri: String, name: String): File {
        dir.mkdirs()
        val u = Uri.parse(uri)
        val open = { context.contentResolver.openFileDescriptor(u, "r") ?: throw NovaException(ErrorKind.STORAGE, "Dosya bulunamadı.") }
        val size = try { open().use { it.statSize } } catch (e: IOException) { throw NovaException(ErrorKind.STORAGE, "Dosya bulunamadı.", cause = e) }
        if (size > 0 && dir.usableSpace < size + SPARE) throw NovaException(ErrorKind.STORAGE_FULL)
        val target = File(dir, UUID.randomUUID().toString() + FileTypes.extOf(name).let { if (it.isEmpty()) "" else ".$it" })
        val temp = File(target.path + TEMP)
        try {
            var n = 0L
            (context.contentResolver.openInputStream(u) ?: throw NovaException(ErrorKind.STORAGE)).use { input -> temp.outputStream().use { out -> n = input.copyTo(out, 256 * 1024); out.fd.sync() } }
            if (n == 0L || size > 0 && n != size || temp.length() != n || !temp.renameTo(target)) throw NovaException(ErrorKind.STORAGE, "Dosya eksiksiz kopyalanamadı.")
            return target
        } finally { temp.delete() }
    }

    private suspend fun releaseOne(i: VaultItem) {
        val s = settings.settings.first()
        val p = publisher.publish(file(i.file), i.name, i.kind, i.folder, s.folderFor(i.kind))
        val subs = i.subs.mapNotNull { x -> runCatching { publisher.publish(file(x.file), x.name, i.kind, i.folder, s.folderFor(i.kind)) }.getOrNull()?.let { x to it } }
        if (s.keepHistory) {
            fun row(name: String, uri: String, sha: String, size: Long, kind: MediaKind, group: String?) = DownloadEntity(0, "", "", if (group == null) i.title else name, name, i.folder, kind, Transport.HTTP, i.thumbnail.takeIf { group == null }, i.platform, i.quality.takeIf { group == null },
                groupId = group, status = DownloadStatus.DONE, totalBytes = size, doneBytes = size, fileUri = uri, sha256 = sha, finishedAt = System.currentTimeMillis())
            val id = dao.insert(listOf(row(p.name, p.uri, p.sha256, p.size, i.kind, null))).single()
            dao.insert(subs.map { (_, q) -> row(q.name, q.uri, q.sha256, q.size, MediaKind.FILE, "sub:$id") })
        }
        // Çıkarılamayan altyazı silinmez; bir sonraki açılışta tek başına görünür.
        save(_items.value - i); file(i.file).delete(); subs.forEach { file(it.first.file).delete() }
    }

    private fun save(items: List<VaultItem>) {
        dir.mkdirs()
        val a = JSONArray(items.map { i -> JSONObject().put("f", i.file).put("n", i.name).put("t", i.title).put("k", i.kind.name).put("s", i.size).put("d", i.folder).put("p", i.platform).putOpt("q", i.quality).putOpt("i", i.thumbnail)
            .put("a", JSONArray(i.subs.map { JSONObject().put("f", it.file).put("n", it.name) })) })
        // Yarım yazılmış liste kalmasın: önce yanına yazılır, sonra tek adımda yerine geçer.
        val next = File(index.path + ".yaz")
        next.outputStream().use { it.write(a.toString().toByteArray()); it.fd.sync() }
        Files.move(next.toPath(), index.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        _items.value = items
    }

    /** Liste okunamasa bile dosyalar kaybolmaz: listede adı geçmeyenler de gösterilir. */
    private fun load(): List<VaultItem> {
        val files = dir.listFiles().orEmpty().filter { it.isFile && !it.name.startsWith("liste.json") }
        files.filter { it.name.endsWith(TEMP) }.forEach { it.delete() }
        val kept = files.filter { !it.name.endsWith(TEMP) }.associateBy { it.name }
        val listed = runCatching {
            val a = JSONArray(index.readText())
            List(a.length()) { n ->
                val o = a.getJSONObject(n); val subs = o.getJSONArray("a")
                VaultItem(o.getString("f"), o.getString("n"), o.getString("t"), MediaKind.valueOf(o.getString("k")), o.getLong("s"), o.optString("d"), o.optString("p"), o.optString("q").ifEmpty { null }, o.optString("i").ifEmpty { null },
                    List(subs.length()) { subs.getJSONObject(it).let { x -> VaultSub(x.getString("f"), x.getString("n")) } })
            }
        }.getOrDefault(emptyList()).filter { it.file in kept }
        val known = listed.flatMap { i -> i.subs.map { it.file } + i.file }.toSet()
        return listed + kept.values.filter { it.name !in known }.map { f ->
            val name = "Kurtarılan ${f.name.take(6)}" + f.extension.let { if (it.isEmpty()) "" else ".$it" }
            VaultItem(f.name, name, name.substringBeforeLast('.'), FileTypes.kindOf(f.extension), f.length())
        }
    }

    companion object { const val DIR = "kilitli"; private const val TEMP = ".yeni"; private const val SPARE = 50L shl 20 }
}
