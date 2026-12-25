package com.nova.downloader.engine

import com.nova.downloader.core.FileTypes
import com.nova.downloader.core.ImageItem
import com.nova.downloader.core.Names
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.atomic.AtomicLongArray
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.inject.Inject
import javax.inject.Singleton

data class BundleItem(val url: String, val name: String, val headers: Map<String, String>)

/** Birden çok görseli indirip tek ZIP yapar. Biten görseller yeniden indirilmez, bu yüzden duraklatılabilir. */
@Singleton
class BundleTask @Inject constructor(private val http: HttpDownloader) {
    /** İlerleme bayt değil görsel sayısıdır; toplam boyut önceden bilinmez. */
    suspend fun download(items: List<BundleItem>, dir: File, retries: Int, onProgress: (done: Long, total: Long, bytes: Long) -> Unit): File = coroutineScope {
        val parts = File(dir, "parca").apply { mkdirs() }
        val gate = Semaphore(6)
        val bytes = AtomicLongArray(items.size)
        val finished = AtomicLongArray(items.size)
        fun report() = onProgress((0 until items.size).sumOf { finished[it] }, items.size.toLong(), (0 until items.size).sumOf { bytes[it] })
        val files = items.mapIndexed { i, item ->
            async {
                gate.withPermit {
                    val file = File(parts, "$i")
                    val ok = File(parts, "$i.tamam")
                    if (!ok.exists()) {
                        http.download(HttpJob(item.url, item.headers, file, 1, retries, rejectHtml = true, small = true)) { d, _ -> bytes[i] = d; report() }
                        ok.createNewFile()
                    }
                    bytes[i] = file.length(); finished[i] = 1; report()
                    file
                }
            }
        }.awaitAll()
        val zip = File(dir, "paket.zip")
        withContext(Dispatchers.IO) { zip(files, uniqueNames(items), zip) }
        zip
    }

    private suspend fun zip(files: List<File>, names: List<String>, target: File) {
        ZipOutputStream(target.outputStream().buffered()).use { out ->
            // Görseller zaten sıkıştırılmıştır; yeniden sıkıştırmak yalnızca pil harcar.
            out.setLevel(Deflater.NO_COMPRESSION)
            files.forEachIndexed { i, f ->
                currentCoroutineContext().ensureActive()
                out.putNextEntry(ZipEntry(names[i]))
                f.inputStream().use { it.copyTo(out, 64 * 1024) }
                out.closeEntry()
            }
        }
    }

    companion object {
        fun uniqueNames(items: List<BundleItem>): List<String> {
            val seen = HashSet<String>()
            return items.map { item ->
                val clean = Names.sanitize(item.name)
                val ext = FileTypes.extOf(clean)
                val stem = if (ext.isEmpty()) clean else clean.dropLast(ext.length + 1)
                generateSequence(0) { it + 1 }.map { n -> (if (n == 0) stem else "${stem}_$n") + if (ext.isEmpty()) "" else ".$ext" }.first { seen.add(it.lowercase()) }
            }
        }

        fun toJson(items: List<BundleItem>): String = JSONObject().put("items", JSONArray(items.map {
            JSONObject().put("url", it.url).put("name", it.name).put("headers", JSONObject(it.headers))
        })).toString()

        fun fromJson(s: String): List<BundleItem> = JSONObject(s).getJSONArray("items").let { a ->
            List(a.length()) { a.getJSONObject(it).let { o -> BundleItem(o.getString("url"), o.getString("name"), headersFrom(o.getJSONObject("headers").toString())) } }
        }
    }
}

fun headersFrom(json: String): Map<String, String> = JSONObject(json).let { o -> o.keys().asSequence().associateWith { o.getString(it) } }
fun headersToJson(h: Map<String, String>): String = JSONObject(h).toString()

/** Dosya adı uzantısızsa ya da sunucu farklı bir tür bildiriyorsa doğru uzantıyı ekler. */
fun withExtension(name: String, mime: String?, url: String): String {
    val current = FileTypes.extOf(name)
    val known = FileTypes.video + FileTypes.audio + FileTypes.image + setOf("zip", "pdf", "apk", "srt", "vtt")
    val real = FileTypes.extForMime(mime)
    if (real != null && real in FileTypes.image && current in FileTypes.image && current != real && !(real == "jpg" && current == "jpeg") && !(real == "png" && current == "apng") && !(real == "tif" && current == "tiff"))
        return name.dropLast(current.length) + real
    if (current in known) return name
    val ext = real ?: FileTypes.extOf(url).takeIf { it.isNotEmpty() } ?: return name
    return if (current == ext) name else "$name.$ext"
}

fun ImageItem.nameOr(fallback: String): String = fileName ?: fallback
