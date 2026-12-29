package com.nova.downloader.engine

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.TimeUnit
import javax.inject.Inject

/** MP3 dosyasına parça adını, sanatçıyı ve kapağı yazar. Yalnızca süstür: hatası inmiş dosyayı bozmaz ve indirmeyi durdurmaz. */
class AudioTagger @Inject constructor(client: OkHttpClient) {
    private val http = client.newBuilder().callTimeout(15, TimeUnit.SECONDS).build()

    suspend fun tag(file: File, title: String?, artist: String?, coverUrl: String?, headers: Map<String, String>) {
        if (title == null && artist == null && coverUrl == null) return
        val out = File(file.path + ".etiket")
        try {
            runInterruptible(Dispatchers.IO) {
                val cover = coverUrl?.let { runCatching { cover(it, headers) }.getOrNull() }
                Id3.write(file, out, title, artist, cover)
                check(out.length() > 0); Files.move(out.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } catch (e: CancellationException) { throw e } catch (_: Exception) { /* Dosya etiketsiz kalır. */ } finally { out.delete() }
    }

    /** Kapağı JPEG olarak [to] dosyasına yazar; alınamazsa false. [square]: müzik için ortası kare kesilir. */
    suspend fun picture(url: String, headers: Map<String, String>, square: Boolean, to: File): Boolean = runInterruptible(Dispatchers.IO) {
        try { cover(url, headers, square)?.let { to.writeBytes(it); true } ?: false } catch (_: java.io.IOException) { false } catch (_: IllegalArgumentException) { false }
    }

    private fun cover(url: String, headers: Map<String, String>, middle: Boolean = true): ByteArray? {
        val bytes = http.newCall(Request.Builder().url(url).apply { headers["Referer"]?.let { header("Referer", it) } }.build()).execute().use { r ->
            if (!r.isSuccessful) return null
            r.body!!.source().let { s -> if (s.request(MAX + 1)) return null; s.buffer.readByteArray() }
        }
        return if (middle) square(bytes) else jpeg(bytes)
    }

    companion object {
        private const val MAX = 8L shl 20
        private const val SIDE = 800

        /** Siteler kapağı çoğunlukla WebP verir; video kapları JPEG ister. */
        fun jpeg(bytes: ByteArray): ByteArray? {
            val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }; BitmapFactory.decodeByteArray(bytes, 0, bytes.size, size)
            var sample = 1; while (maxOf(size.outWidth, size.outHeight) / sample > 1920) sample *= 2
            val b = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
            return ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
        }

        /** Müzik uygulamaları kapağı kare gösterir; görselin ortası alınır. */
        fun square(bytes: ByteArray): ByteArray? {
            val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }; BitmapFactory.decodeByteArray(bytes, 0, bytes.size, size)
            var sample = 1; while (minOf(size.outWidth, size.outHeight) / (sample * 2) >= SIDE) sample *= 2
            val src = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
            val edge = minOf(src.width, src.height); val side = minOf(edge, SIDE); val x = (src.width - edge) / 2; val y = (src.height - edge) / 2
            val b = Bitmap.createBitmap(side, side, Bitmap.Config.RGB_565)
            android.graphics.Canvas(b).drawBitmap(src, Rect(x, y, x + edge, y + edge), Rect(0, 0, side, side), android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG))
            return ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.JPEG, 88, it) }.toByteArray()
        }
    }
}

/** MP3'ün başındaki ID3v2.3 etiketi. */
object Id3 {
    fun write(source: File, target: File, title: String?, artist: String?, cover: ByteArray?) {
        val frames = ByteArrayOutputStream()
        title?.let { frames.write(text("TIT2", it)) }; artist?.let { frames.write(text("TPE1", it)) }
        cover?.let { frames.write(frame("APIC", byteArrayOf(0) + "image/jpeg".toByteArray() + byteArrayOf(0, 3, 0) + it)) }
        val body = frames.toByteArray()
        source.inputStream().buffered().use { input ->
            // Eski etiket atlanır; yoksa okunan baytlar olduğu gibi sesin başıdır.
            val head = ByteArray(10).let { b -> var n = 0; while (n < 10) { val r = input.read(b, n, 10 - n); if (r < 0) break; n += r }; b.copyOf(n) }
            val old = head.size == 10 && head[0] == 'I'.code.toByte() && head[1] == 'D'.code.toByte() && head[2] == '3'.code.toByte()
            target.outputStream().buffered().use { out ->
                out.write("ID3".toByteArray()); out.write(byteArrayOf(3, 0, 0)); out.write(synchsafe(body.size)); out.write(body)
                if (old) { var left = size(head) + if (head[5].toInt() and 0x10 != 0) 10L else 0L; while (left > 0) { val n = input.skip(left); if (n <= 0) break; left -= n } } else out.write(head)
                input.copyTo(out)
            }
        }
    }

    private fun size(h: ByteArray) = (6..9).fold(0L) { n, i -> n shl 7 or (h[i].toLong() and 0x7f) }
    private fun synchsafe(n: Int) = byteArrayOf((n shr 21 and 0x7f).toByte(), (n shr 14 and 0x7f).toByte(), (n shr 7 and 0x7f).toByte(), (n and 0x7f).toByte())
    private fun text(id: String, s: String) = frame(id, byteArrayOf(1, 0xff.toByte(), 0xfe.toByte()) + s.toByteArray(Charsets.UTF_16LE))
    private fun frame(id: String, data: ByteArray) = id.toByteArray() + byteArrayOf((data.size shr 24).toByte(), (data.size shr 16).toByte(), (data.size shr 8).toByte(), data.size.toByte(), 0, 0) + data
}
