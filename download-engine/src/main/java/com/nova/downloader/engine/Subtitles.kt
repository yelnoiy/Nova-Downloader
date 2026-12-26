package com.nova.downloader.engine

import java.io.File

/** Videonun yalnızca bir bölümü indiyse altyazının da o bölümü bırakılır ve süreleri baştan başlatılır. */
object Subtitles {
    private val TIMES = Regex("((?:\\d+:)?\\d{2}:\\d{2}[.,]\\d{3})( --> )((?:\\d+:)?\\d{2}:\\d{2}[.,]\\d{3})")

    fun clip(file: File, start: Long, end: Long?) { file.writeText(clip(file.readText(), start, end)) }

    fun clip(text: String, start: Long, end: Long?): String {
        val from = start * 1000; val to = end?.times(1000) ?: Long.MAX_VALUE
        var n = 0
        return text.replace("\r\n", "\n").trim().split(Regex("\n{2,}")).mapNotNull { block ->
            val lines = block.lines(); val at = lines.indexOfFirst { TIMES.containsMatchIn(it) }
            // WEBVTT başlığı gibi süresi olmayan bölümler olduğu gibi kalır.
            if (at < 0) return@mapNotNull block
            val m = TIMES.find(lines[at])!!
            val a = millis(m.groupValues[1]); val b = millis(m.groupValues[3])
            if (b <= from || a >= to) return@mapNotNull null
            val comma = ',' in m.groupValues[1]; n++
            val time = lines[at].replaceRange(m.range, write((a - from).coerceAtLeast(0), comma) + " --> " + write(minOf(b, to) - from, comma))
            (lines.take(at).map { if (it.trim().toIntOrNull() != null) "$n" else it } + time + lines.drop(at + 1)).joinToString("\n")
        }.joinToString("\n\n") + "\n"
    }

    private fun millis(t: String): Long = t.split(':', '.', ',').map { it.toLong() }.let { p -> val k = p.size; (if (k == 4) p[0] else 0) * 3_600_000 + p[k - 3] * 60_000 + p[k - 2] * 1000 + p[k - 1] }
    private fun write(ms: Long, comma: Boolean) = "%02d:%02d:%02d%s%03d".format(ms / 3_600_000, ms / 60_000 % 60, ms / 1000 % 60, if (comma) "," else ".", ms % 1000)
}
