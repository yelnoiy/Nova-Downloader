package com.nova.downloader.engine

import java.io.File

/** Videonun yalnızca bir bölümü indiyse altyazının da o bölümü bırakılır ve süreleri baştan başlatılır. */
object Subtitles {
    private val TIMES = Regex("((?:\\d+:)?\\d{2}:\\d{2}[.,]\\d{3})( --> )((?:\\d+:)?\\d{2}:\\d{2}[.,]\\d{3})")

    fun clip(file: File, start: Long, end: Long?) { file.writeText(clip(file.readText(), start, end)) }

    fun clip(text: String, start: Long, end: Long?): String = retime(text, start * 1000, end?.times(1000), 1.0)

    /** Videodan çıkarılan [cuts] (milisaniye) kadar altyazıyı da kısaltır; yalnızca çıkarılan yerde konuşulan satırlar silinir. */
    fun cut(text: String, cuts: List<Pair<Long, Long>>): String {
        val merged = cuts.filter { it.second > it.first }.sortedBy { it.first }.fold(emptyList<Pair<Long, Long>>()) { all, c ->
            val last = all.lastOrNull(); if (last != null && c.first <= last.second) all.dropLast(1) + (last.first to maxOf(last.second, c.second)) else all + c
        }
        fun moved(t: Long) = t - merged.sumOf { (a, b) -> (minOf(t, b) - a).coerceAtLeast(0) }
        return shift(text) { a, b -> (moved(a) to moved(b)).takeIf { it.second > it.first } }
    }

    /** Metinde süre satırı var mı. */
    fun valid(text: String) = TIMES.containsMatchIn(text)

    /** UTF-8 değilse Türkçe Windows kodlaması sayılır. */
    fun decode(bytes: ByteArray): String = when {
        bytes.size > 1 && bytes[0] == 0xff.toByte() && bytes[1] == 0xfe.toByte() -> bytes.toString(Charsets.UTF_16LE)
        bytes.size > 1 && bytes[0] == 0xfe.toByte() && bytes[1] == 0xff.toByte() -> bytes.toString(Charsets.UTF_16BE)
        else -> try { Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString() } catch (e: java.nio.charset.CharacterCodingException) { bytes.toString(java.nio.charset.Charset.forName("windows-1254")) }
    }.removePrefix("\uFEFF")

    /** [from]-[until] (milisaniye) arasını bırakır, baştan başlatır ve [speed] kadar hızlandırır. */
    fun retime(text: String, from: Long, until: Long?, speed: Double): String {
        val to = until ?: Long.MAX_VALUE
        return shift(text) { a, b -> if (b <= from || a >= to) null else ((a - from).coerceAtLeast(0) / speed).toLong() to ((minOf(b, to) - from) / speed).toLong() }
    }

    /** Her satırın süresini [move] ile değiştirir; null dönen satır silinir. */
    private fun shift(text: String, move: (Long, Long) -> Pair<Long, Long>?): String {
        var n = 0
        return text.replace("\r\n", "\n").trim().split(Regex("\n{2,}")).mapNotNull { block ->
            val lines = block.lines(); val at = lines.indexOfFirst { TIMES.containsMatchIn(it) }
            // WEBVTT başlığı gibi süresi olmayan bölümler olduğu gibi kalır.
            if (at < 0) return@mapNotNull block
            val m = TIMES.find(lines[at])!!
            val (a, b) = move(millis(m.groupValues[1]), millis(m.groupValues[3])) ?: return@mapNotNull null
            val comma = ',' in m.groupValues[1]; n++
            val time = lines[at].replaceRange(m.range, write(a, comma) + " --> " + write(b, comma))
            (lines.take(at).map { if (it.trim().toIntOrNull() != null) "$n" else it } + time + lines.drop(at + 1)).joinToString("\n")
        }.joinToString("\n\n") + "\n"
    }

    private fun millis(t: String): Long = t.split(':', '.', ',').map { it.toLong() }.let { p -> val k = p.size; (if (k == 4) p[0] else 0) * 3_600_000 + p[k - 3] * 60_000 + p[k - 2] * 1000 + p[k - 1] }
    private fun write(ms: Long, comma: Boolean) = "%02d:%02d:%02d%s%03d".format(ms / 3_600_000, ms / 60_000 % 60, ms / 1000 % 60, if (comma) "," else ".", ms % 1000)
}
