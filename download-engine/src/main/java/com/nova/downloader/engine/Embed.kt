package com.nova.downloader.engine

import java.io.File
import java.util.Locale

/** İnen dosyanın içine konacaklar. [cover] JPEG dosyasıdır; [subtitles] adları "media.tr.srt" gibi dil taşır. */
data class Embed(val title: String? = null, val artist: String? = null, val page: String? = null, val cover: File? = null, val subtitles: List<File> = emptyList()) {
    val empty get() = title == null && artist == null && cover == null && subtitles.isEmpty()
}

/** Görüntü ve ses yeniden işlenmez; yalnızca kap yeniden yazılır. */
object EmbedArgs {
    private val mp4 = setOf("mp4", "m4v", "mov", "m4a")
    private val covers = mp4 + "mkv" + "flac"
    private val subs = mapOf("mp4" to "mov_text", "m4v" to "mov_text", "mov" to "mov_text", "mkv" to "srt", "webm" to "webvtt")

    fun supports(ext: String) = ext in covers || ext == "webm"
    fun coverFits(ext: String) = ext in covers
    fun subtitlesFit(ext: String) = ext in subs

    /** [log]: "ffmpeg -i" çıktısı; yeni akışların sırası dosyada zaten bulunanlardan sonra gelir. */
    fun build(from: File, ext: String, e: Embed, log: String, to: File): List<String> {
        val streams = log.lines().filter { "Stream #" in it }
        val videos = streams.count { "Video:" in it }; val texts = streams.count { "Subtitle:" in it }; val attached = streams.count { "Attachment:" in it }
        val cover = e.cover?.takeIf { coverFits(ext) && streams.none { l -> "attached pic" in l } }
        val pictured = cover != null && ext != "mkv"
        val lines = e.subtitles.takeIf { subtitlesFit(ext) }.orEmpty()
        return buildList {
            addAll(listOf("-hide_banner", "-nostdin", "-y", "-i", from.path))
            if (pictured) { add("-i"); add(cover!!.path) }
            lines.forEach { add("-i"); add(it.path) }
            add("-map"); add("0")
            if (pictured) { add("-map"); add("1:v:0") }
            lines.indices.forEach { add("-map"); add("${it + if (pictured) 2 else 1}:s:0") }
            addAll(listOf("-dn", "-ignore_unknown", "-c", "copy"))
            // Yalnızca yeni altyazılar çevrilir; dosyada olanlar olduğu gibi kalır.
            lines.forEachIndexed { i, f ->
                add("-c:s:${texts + i}"); add(subs.getValue(ext))
                language(f)?.let { add("-metadata:s:s:${texts + i}"); add("language=$it") }
            }
            if (pictured) { add("-disposition:v:$videos"); add("attached_pic"); add("-metadata:s:v:$videos"); add("comment=Cover (front)") }
            e.title?.let { add("-metadata"); add("title=$it") }
            e.artist?.let { add("-metadata"); add("artist=$it") }
            e.page?.let { add("-metadata"); add("comment=$it") }
            if (cover != null && !pictured) addAll(listOf("-attach", cover.path, "-metadata:s:t:$attached", "mimetype=image/jpeg", "-metadata:s:t:$attached", "filename=cover.jpg"))
            if (ext in mp4) { add("-movflags"); add("+faststart") }
            add(to.path)
        }
    }

    /** "media.tr.srt" → "tur"; kaplar üç harfli dil kodu ister. */
    fun language(f: File): String? = f.name.substringBeforeLast('.').substringAfter('.', "").substringBefore('-').takeIf { it.length in 2..3 }
        ?.let { runCatching { Locale(it).isO3Language }.getOrNull() }?.takeIf { it.isNotEmpty() }

    /** Çıktının uzantısı; FFmpeg "m4v" için daha dar bir kap seçer. */
    fun output(ext: String) = if (ext == "m4v") "mp4" else ext

}
