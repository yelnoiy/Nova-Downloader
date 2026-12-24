package com.nova.downloader.analyzer

/** Video verisinin ilk baytlarından gerçek kare boyutunu okur; çözüm yapmaz. Bilinmeyen biçimde null döner. */
object FrameSize {
    fun of(data: ByteArray): Pair<Int, Int>? = runCatching { if (isTs(data)) ts(data) else mp4(data) }.getOrNull()?.takeIf { (w, h) -> w in 64..16384 && h in 64..16384 }

    private fun ByteArray.u(i: Int) = this[i].toInt() and 0xff
    private fun ByteArray.u16(i: Int) = u(i) shl 8 or u(i + 1)
    private fun isTs(d: ByteArray) = d.size >= 377 && d.u(0) == 0x47 && d.u(188) == 0x47 && d.u(376) == 0x47

    /** MPEG-TS: görüntü akışının paketleri birleştirilir ve H.264 ayar bloğu (SPS) aranır. */
    private fun ts(d: ByteArray): Pair<Int, Int>? {
        val streams = HashMap<Int, java.io.ByteArrayOutputStream>()
        for (p in 0..d.size - 188 step 188) {
            if (d.u(p) != 0x47) break
            val control = d.u(p + 3) shr 4 and 3
            if (control and 1 == 0) continue
            val from = p + 4 + if (control == 3) 1 + d.u(p + 4) else 0
            if (from >= p + 188) continue
            val pid = d.u16(p + 1) and 0x1fff
            val starts = d.u(p + 1) and 0x40 != 0
            val video = starts && from + 4 <= p + 188 && d.u16(from) == 0 && d.u(from + 2) == 1 && d.u(from + 3) in 0xe0..0xef
            if (video) streams.getOrPut(pid) { java.io.ByteArrayOutputStream() }
            streams[pid]?.write(d, from, p + 188 - from)
        }
        for (s in streams.values) {
            val b = s.toByteArray()
            for (i in 0 until b.size - 8) if (b[i].toInt() == 0 && b[i + 1].toInt() == 0 && b.u(i + 2) == 1 && b.u(i + 3) and 0x1f == 7 && b.u(i + 3) and 0x80 == 0) sps(b, i + 4)?.let { return it }
        }
        return null
    }

    /** MP4: "stsd" içindeki görüntü kaydında genişlik ve yükseklik sabit yerdedir. */
    private fun mp4(d: ByteArray): Pair<Int, Int>? {
        fun at(i: Int, s: String) = i + 4 <= d.size && s.indices.all { d[i + it] == s[it].code.toByte() }
        for (i in 0 until d.size - 4) if (at(i, "stsd")) {
            val entry = i + 16
            if (VIDEO_CODES.any { at(entry, it) } && entry + 32 <= d.size) return d.u16(entry + 28) to d.u16(entry + 30)
        }
        return null
    }

    internal fun sps(raw: ByteArray, start: Int): Pair<Int, Int>? {
        // 00 00 03 dizisindeki 03 yalnızca kaçış baytıdır.
        val clean = java.io.ByteArrayOutputStream(); var zeros = 0; var i = start
        while (i < raw.size && clean.size() < 256) {
            val v = raw.u(i++)
            if (zeros >= 2 && v == 3) { zeros = 0; continue }
            if (zeros >= 2 && v == 1) break
            zeros = if (v == 0) zeros + 1 else 0
            clean.write(v)
        }
        val b = Bits(clean.toByteArray())
        val profile = b.read(8); b.read(16); b.ue()
        var chroma = 1
        if (profile in HIGH) {
            chroma = b.ue(); if (chroma == 3) b.read(1)
            b.ue(); b.ue(); b.read(1)
            if (b.read(1) == 1) repeat(if (chroma != 3) 8 else 12) { n ->
                if (b.read(1) == 1) { var last = 8; var next = 8; repeat(if (n < 6) 16 else 64) { if (next != 0) next = (last + b.se() + 256) % 256; if (next != 0) last = next } }
            }
        }
        b.ue()
        when (b.ue()) { 0 -> b.ue(); 1 -> { b.read(1); b.se(); b.se(); repeat(b.ue().coerceAtMost(255)) { b.se() } } }
        b.ue(); b.read(1)
        val mbWidth = b.ue() + 1; val mbHeight = b.ue() + 1
        val frameOnly = b.read(1); if (frameOnly == 0) b.read(1)
        b.read(1)
        var w = mbWidth * 16; var h = mbHeight * 16 * (2 - frameOnly)
        if (b.read(1) == 1) {
            val unitX = if (chroma == 1 || chroma == 2) 2 else 1; val unitY = (if (chroma == 1) 2 else 1) * (2 - frameOnly)
            w -= (b.ue() + b.ue()) * unitX; h -= (b.ue() + b.ue()) * unitY
        }
        return (w to h).takeIf { w in 64..16384 && h in 64..16384 }
    }

    private class Bits(private val d: ByteArray) {
        private var pos = 0
        fun read(n: Int): Int { var v = 0; repeat(n) { v = v shl 1 or (d[pos shr 3].toInt() shr (7 - (pos and 7)) and 1); pos++ }; return v }
        fun ue(): Int { var z = 0; while (read(1) == 0) { z++; require(z < 31) }; return (1 shl z) - 1 + read(z) }
        fun se(): Int { val k = ue(); return if (k and 1 == 1) (k + 1) / 2 else -(k / 2) }
    }

    private val HIGH = setOf(100, 110, 122, 244, 44, 83, 86, 118, 128, 138, 139, 134, 135)
    private val VIDEO_CODES = listOf("avc1", "avc3", "hvc1", "hev1", "dvh1", "dvhe", "av01", "vp09", "mp4v")
}
