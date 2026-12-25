package com.nova.downloader.core

import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.util.zip.InflaterInputStream

/**
 * Eski dosya ile küçük yamadan yeni dosyayı üretir. Bellekte yalnızca küçük tamponlar tutulur.
 *
 * Yama: 8 baytlık imza, yeni dosyanın boyu, üç sıkıştırılmış akışın boyları ve akışların kendisi.
 * Emir akışındaki işler: KOPYA (eskiden aynen al), FARK (eski bayta fark ekle), VERİ (yeni baytlar).
 */
object ApkPatch {
    const val MAGIC = 0x5A454D59414D4131L
    const val END = 0
    const val COPY = 1
    const val ADD = 2
    const val DATA = 3
    private const val HEADER = 8 + 8 + 3 * 8L
    private const val BUFFER = 64 * 1024

    /** Bozuk yamada [IOException] atar. Sonucun doğruluğunu çağıran, dosyanın özetiyle denetlemelidir. */
    fun apply(old: File, patch: File, target: File, checkpoint: () -> Unit = {}) {
        val sizes = LongArray(3)
        val total: Long
        DataInputStream(patch.inputStream().buffered()).use { d ->
            if (d.readLong() != MAGIC) throw IOException("Yama tanınmadı.")
            total = d.readLong(); for (i in 0..2) sizes[i] = d.readLong()
        }
        if (total < 0 || sizes.any { it < 0 } || HEADER + sizes.sum() != patch.length()) throw IOException("Yama eksik veya bozuk.")
        fun stream(i: Int): InputStream {
            val input = patch.inputStream()
            try { skip(input, HEADER + sizes.take(i).sum()) } catch (e: IOException) { input.close(); throw e }
            return InflaterInputStream(BufferedInputStream(input, BUFFER))
        }
        RandomAccessFile(old, "r").use { base ->
            DataInputStream(BufferedInputStream(stream(0))).use { orders -> stream(1).use { diffs -> stream(2).use { fresh ->
                target.outputStream().use { out -> run(base, orders, diffs, fresh, out, total, checkpoint) }
            } } }
        }
    }

    private fun run(base: RandomAccessFile, orders: DataInputStream, diffs: InputStream, fresh: InputStream, out: OutputStream, total: Long, checkpoint: () -> Unit) {
        val a = ByteArray(BUFFER); val b = ByteArray(BUFFER)
        var written = 0L
        while (true) {
            val order = orders.readUnsignedByte()
            if (order == END) break
            var left = orders.readInt().toLong()
            if (left <= 0 || written + left > total) throw IOException("Yama bozuk.")
            if (order == COPY || order == ADD) {
                val at = orders.readInt().toLong()
                if (at < 0 || at + left > base.length()) throw IOException("Yama bu sürüme ait değil.")
                base.seek(at)
            } else if (order != DATA) throw IOException("Yama bozuk.")
            written += left
            while (left > 0) {
                checkpoint()
                val n = minOf(left, BUFFER.toLong()).toInt()
                if (order == DATA) full(fresh, a, n) else base.readFully(a, 0, n)
                if (order == ADD) { full(diffs, b, n); for (i in 0 until n) a[i] = (a[i] + b[i]).toByte() }
                out.write(a, 0, n); left -= n
            }
        }
        if (written != total) throw IOException("Yama eksik.")
    }

    private fun full(input: InputStream, into: ByteArray, n: Int) {
        var at = 0
        while (at < n) { val r = input.read(into, at, n - at); if (r < 0) throw EOFException("Yama eksik."); at += r }
    }

    private fun skip(input: InputStream, count: Long) {
        var left = count
        while (left > 0) { val s = input.skip(left); if (s <= 0) throw EOFException("Yama eksik."); left -= s }
    }
}
