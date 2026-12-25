package com.nova.downloader.patch

import com.nova.downloader.core.ApkPatch
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream

/**
 * İki dosyanın farkını bsdiff yöntemiyle çıkarır: birebir aynı olmasa da büyük ölçüde benzeyen bölgeler
 * eski bayta eklenecek farklar olarak yazılır. Kod dosyasında kayan adreslerin farkı çoğunlukla sıfırdır ve iyi sıkışır.
 */
class PatchBuilder(private val old: ByteArray, private val new: ByteArray) {
    private val oldView = ByteBuffer.wrap(old)
    private val newView = ByteBuffer.wrap(new)
    private val head = IntArray(1 shl BITS) { -1 }
    private val prev = IntArray(old.size)
    private val orderBytes = ByteArrayOutputStream(); private val orders = DataOutputStream(orderBytes)
    private val diffs = ByteArrayOutputStream()
    private val fresh = ByteArrayOutputStream()
    private var foundAt = 0

    private fun slot(v: Long) = ((v * -7046029254386353131L) ushr (64 - BITS)).toInt()

    fun build(): ByteArray {
        for (i in 0..old.size - SEED) { val s = slot(oldView.getLong(i)); prev[i] = head[s]; head[s] = i }
        scan()
        orders.writeByte(ApkPatch.END)
        val parts = listOf(orderBytes, diffs, fresh).map(::pack)
        return ByteArrayOutputStream().also { o -> DataOutputStream(o).run { writeLong(ApkPatch.MAGIC); writeLong(new.size.toLong()); parts.forEach { writeLong(it.size.toLong()) }; parts.forEach { write(it) } } }.toByteArray()
    }

    private fun same(o: Int, n: Int): Int { var k = 0; val max = minOf(old.size - o, new.size - n); while (k < max && old[o + k] == new[n + k]) k++; return k }

    /** [at] konumundaki en uzun eşleşme; önce sürmekte olan hiza denenir. */
    private fun search(at: Int, shift: Int): Int {
        var best = 0
        if (at + shift in old.indices) { best = same(at + shift, at); foundAt = at + shift }
        if (best >= ENOUGH || at > new.size - SEED) return best
        var c = head[slot(newView.getLong(at))]; var tries = CHAIN
        while (c >= 0 && tries-- > 0) {
            if (c + best < old.size && at + best < new.size && old[c + best] == new[at + best]) { val n = same(c, at); if (n > best) { best = n; foundAt = c; if (n >= ENOUGH) break } }
            c = prev[c]
        }
        return best
    }

    private fun scan() {
        var scan = 0; var len = 0; var pos = 0; var lastScan = 0; var lastPos = 0; var shift = 0
        fun aligned(i: Int) = i + shift in old.indices && old[i + shift] == new[i]
        while (scan < new.size) {
            var score = 0
            scan += len
            var counted = scan
            while (scan < new.size) {
                len = search(scan, shift); pos = foundAt
                while (counted < scan + len) { if (aligned(counted)) score++; counted++ }
                if (len == score && len != 0 || len > score + 8) break
                if (counted > scan) { if (aligned(scan)) score-- } else counted = scan + 1
                scan++
            }
            if (len != score || scan == new.size) {
                var forward = 0
                run {
                    var s = 0; var top = 0; var i = 0
                    while (lastScan + i < scan && lastPos + i < old.size) { if (old[lastPos + i] == new[lastScan + i]) s++; i++; if (s * 2 - i > top * 2 - forward) { top = s; forward = i } }
                }
                var back = 0
                if (scan < new.size) {
                    var s = 0; var top = 0; var i = 1
                    while (scan >= lastScan + i && pos >= i) { if (old[pos - i] == new[scan - i]) s++; if (s * 2 - i > top * 2 - back) { top = s; back = i }; i++ }
                }
                if (lastScan + forward > scan - back) {
                    val overlap = lastScan + forward - (scan - back)
                    var s = 0; var top = 0; var cut = 0
                    for (i in 0 until overlap) {
                        if (new[lastScan + forward - overlap + i] == old[lastPos + forward - overlap + i]) s++
                        if (new[scan - back + i] == old[pos - back + i]) s--
                        if (s > top) { top = s; cut = i + 1 }
                    }
                    forward += cut - overlap; back -= cut
                }
                similar(lastPos, lastScan, forward)
                data(lastScan + forward, scan - back)
                lastScan = scan - back; lastPos = pos - back; shift = pos - scan
            }
        }
    }

    /** Benzer bölgeyi yazar; içindeki uzun ve birebir aynı parçalar tek emirle kopyalanır. */
    private fun similar(o: Int, n: Int, size: Int) {
        var from = 0; var i = 0
        while (i < size) {
            var run = 0
            while (i + run < size && old[o + i + run] == new[n + i + run]) run++
            if (run >= EXACT) { add(o + from, n + from, i - from); order(ApkPatch.COPY, run, o + i); from = i + run }
            i += run + 1
        }
        add(o + from, n + from, size - from)
    }

    private fun add(o: Int, n: Int, size: Int) { if (size > 0) { order(ApkPatch.ADD, size, o); for (i in 0 until size) diffs.write(new[n + i] - old[o + i]) } }
    private fun data(from: Int, to: Int) { if (to > from) { order(ApkPatch.DATA, to - from, null); fresh.write(new, from, to - from) } }
    private fun order(kind: Int, size: Int, at: Int?) { orders.writeByte(kind); orders.writeInt(size); at?.let(orders::writeInt) }

    private fun pack(b: ByteArrayOutputStream) = ByteArrayOutputStream().also { o -> DeflaterOutputStream(o, Deflater(9)).use { b.writeTo(it) } }.toByteArray()

    companion object {
        private const val BITS = 24
        private const val SEED = 8
        private const val CHAIN = 48
        private const val ENOUGH = 4096
        private const val EXACT = 512

        /** Yamayı yazar ve telefonun kullanacağı kodla uygulayıp sonucun birebir aynı olduğunu denetler. */
        fun create(old: File, new: File, patch: File) {
            val fresh = new.readBytes()
            patch.writeBytes(PatchBuilder(old.readBytes(), fresh).build())
            val trial = File(patch.path + ".deneme")
            try { ApkPatch.apply(old, patch, trial); check(trial.readBytes().contentEquals(fresh)) { "Yama aynı dosyayı üretmedi: ${patch.name}" } } finally { trial.delete() }
        }
    }
}
