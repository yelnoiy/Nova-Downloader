package com.nova.downloader.analyzer

import com.nova.downloader.core.ImageItem
import kotlinx.coroutines.CancellationException
import okhttp3.OkHttpClient
import okhttp3.Request
import javax.inject.Inject
import javax.inject.Singleton

/** Görselin tamamını indirmeden, ilk baytlarından çözünürlüğünü ve boyutunu okur. */
@Singleton
class ImageProbe @Inject constructor(private val client: OkHttpClient) {
    suspend fun probe(item: ImageItem): ImageItem {
        if (item.width != null && item.sizeBytes != null) return item
        val request = try {
            Request.Builder().url(item.url).apply { item.headers.forEach { (k, v) -> header(k, v) } }
                
                // Çözünürlük biliniyorsa yalnızca boyut sorulur; küçük resimlerin bant genişliği harcanmaz.
                .header("Range", if (item.width != null && item.height != null) "bytes=0-0" else "bytes=0-65535").header("Accept-Encoding", "identity").build()
        } catch (e: IllegalArgumentException) { return item }
        return try {
            client.newCall(request).runCancellable { r ->
                if (!r.isSuccessful) return@runCancellable item
                val head = r.body!!.source().let { s -> s.request(65536); s.buffer.snapshot(minOf(s.buffer.size, 65536L).toInt()).toByteArray() }
                val size = r.header("Content-Range")?.substringAfterLast('/')?.toLongOrNull() ?: r.header("Content-Length")?.toLongOrNull().takeIf { r.code == 200 }
                val dim = dimensions(head)
                item.copy(width = dim?.first ?: item.width, height = dim?.second ?: item.height, sizeBytes = size)
            }
        } catch (e: CancellationException) { throw e } catch (e: java.io.IOException) { item }
    }

    companion object {
        fun dimensions(b: ByteArray): Pair<Int, Int>? = runCatching { read(b) }.getOrNull()?.takeIf { it.first > 0 && it.second > 0 }

        private fun u(b: ByteArray, i: Int) = b[i].toInt() and 0xff
        private fun be16(b: ByteArray, i: Int) = u(b, i) shl 8 or u(b, i + 1)
        private fun be32(b: ByteArray, i: Int) = be16(b, i) shl 16 or be16(b, i + 2)
        private fun le16(b: ByteArray, i: Int) = u(b, i + 1) shl 8 or u(b, i)
        private fun le24(b: ByteArray, i: Int) = u(b, i + 2) shl 16 or le16(b, i)
        private fun text(b: ByteArray, i: Int, n: Int) = String(b, i, n, Charsets.ISO_8859_1)

        private fun read(b: ByteArray): Pair<Int, Int>? = when {
            u(b, 0) == 0x89 && text(b, 1, 3) == "PNG" -> be32(b, 16) to be32(b, 20)
            text(b, 0, 3) == "GIF" -> le16(b, 6) to le16(b, 8)
            text(b, 0, 2) == "BM" -> (le16(b, 18) or (le16(b, 20) shl 16)) to kotlin.math.abs(le16(b, 22) or (le16(b, 24) shl 16))
            text(b, 0, 4) == "RIFF" && text(b, 8, 4) == "WEBP" -> when (text(b, 12, 4)) {
                "VP8 " -> (le16(b, 26) and 0x3fff) to (le16(b, 28) and 0x3fff)
                "VP8L" -> { val v = le16(b, 21) or (le16(b, 23) shl 16); ((v and 0x3fff) + 1) to ((v ushr 14 and 0x3fff) + 1) }
                "VP8X" -> (le24(b, 24) + 1) to (le24(b, 27) + 1)
                else -> null
            }
            text(b, 4, 4) == "ftyp" -> (0 until b.size - 16).firstOrNull { text(b, it, 4) == "ispe" }?.let { be32(b, it + 8) to be32(b, it + 12) }
            u(b, 0) == 0xff && u(b, 1) == 0xd8 -> jpeg(b)
            else -> null
        }

        private fun jpeg(b: ByteArray): Pair<Int, Int>? {
            var i = 2
            while (i + 9 < b.size) {
                if (u(b, i) != 0xff) { i++; continue }
                val m = u(b, i + 1)
                if (m == 0xff) { i++; continue }
                if (m in 0xc0..0xcf && m != 0xc4 && m != 0xc8 && m != 0xcc) return be16(b, i + 7) to be16(b, i + 5)
                i += if (m == 0x01 || m in 0xd0..0xd9) 2 else 2 + be16(b, i + 2)
            }
            return null
        }
    }
}
