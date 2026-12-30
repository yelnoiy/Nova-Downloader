package com.nova.downloader.core

import java.net.URI
import java.net.URLDecoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object FileTypes {
    val video = setOf("mp4", "mkv", "webm", "mov", "avi", "m4v", "ts", "flv", "3gp")
    val audio = setOf("mp3", "m4a", "aac", "flac", "wav", "ogg", "opus")
    val image = setOf("jpg", "jpeg", "png", "webp", "gif", "avif", "bmp", "tif", "tiff", "apng")
    val manifest = setOf("m3u8", "mpd")

    private val mimes = mapOf(
        "mp4" to "video/mp4", "m4v" to "video/mp4", "mkv" to "video/x-matroska", "webm" to "video/webm", "mov" to "video/quicktime",
        "avi" to "video/x-msvideo", "ts" to "video/mp2t", "flv" to "video/x-flv", "3gp" to "video/3gpp",
        "mp3" to "audio/mpeg", "m4a" to "audio/mp4", "aac" to "audio/aac", "flac" to "audio/flac", "wav" to "audio/x-wav",
        "ogg" to "audio/ogg", "opus" to "audio/opus",
        "jpg" to "image/jpeg", "jpeg" to "image/jpeg", "png" to "image/png", "webp" to "image/webp", "gif" to "image/gif",
        "avif" to "image/avif", "bmp" to "image/bmp", "tif" to "image/tiff", "tiff" to "image/tiff", "apng" to "image/apng",
        "srt" to "application/x-subrip", "vtt" to "text/vtt", "zip" to "application/zip", "pdf" to "application/pdf",
        "apk" to "application/vnd.android.package-archive"
    )

    fun mimeOf(name: String): String = mimes[extOf(name)] ?: "application/octet-stream"

    fun extOf(nameOrUrl: String): String {
        val path = nameOrUrl.substringBefore('?').substringBefore('#').substringAfterLast('/')
        return path.substringAfterLast('.', "").lowercase().takeIf { it.length in 1..5 && it.all(Char::isLetterOrDigit) }.orEmpty()
    }

    fun extForMime(mime: String?): String? {
        val m = mime?.substringBefore(';')?.trim()?.lowercase() ?: return null
        return when (m) {
            "application/vnd.apple.mpegurl", "application/x-mpegurl", "audio/mpegurl" -> "m3u8"
            "application/dash+xml" -> "mpd"
            "audio/mp3" -> "mp3"
            "audio/wav" -> "wav"
            "audio/x-flac" -> "flac"
            else -> mimes.entries.firstOrNull { it.value == m }?.key
        }
    }

    fun kindOf(ext: String): MediaKind = when (ext.lowercase()) {
        in video, in manifest -> MediaKind.VIDEO
        in audio -> MediaKind.AUDIO
        in image -> MediaKind.IMAGE
        else -> MediaKind.FILE
    }
}

object Names {
    private val illegal = Regex("[\\\\/:*?\"<>|\\p{Cntrl}]")
    const val DEFAULT_TEMPLATE = "{baslik}"
    val placeholders = listOf("{baslik}", "{sanatci}", "{platform}", "{kalite}", "{tarih}", "{sira}")

    /** Dosya sistemi için güvenli ad; UTF-8 karşılığı 180 baytı aşmaz. */
    fun sanitize(raw: String, fallback: String = "dosya"): String {
        val cleaned = raw.replace(illegal, " ").replace(Regex("\\s+"), " ").trim().trim('.').trim()
        val out = StringBuilder()
        var bytes = 0
        var i = 0
        while (i < cleaned.length) {
            val cp = cleaned.codePointAt(i)
            val s = String(Character.toChars(cp))
            bytes += s.toByteArray().size
            if (bytes > 180) break
            out.append(s)
            i += s.length
        }
        return out.toString().trim().trimEnd('.').ifEmpty { fallback }
    }

    fun sanitizeFolder(raw: String): String =
        raw.split('/').map { sanitize(it, "") }.filter { it.isNotEmpty() }.joinToString("/")

    fun apply(
        template: String, title: String, author: String? = null, platform: String? = null,
        quality: String? = null, index: Int? = null, now: Long = System.currentTimeMillis()
    ): String {
        val date = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(Date(now))
        val filled = template.ifBlank { DEFAULT_TEMPLATE }
            .replace("{baslik}", title).replace("{sanatci}", author.orEmpty()).replace("{platform}", platform.orEmpty())
            .replace("{kalite}", quality.orEmpty()).replace("{tarih}", date).replace("{sira}", index?.toString().orEmpty())
        val withIndex = if (index != null && "{sira}" !in template) "${filled}_$index" else filled
        return sanitize(withIndex.trim(' ', '-', '_'))
    }

    fun fromUrl(url: String): String {
        val path = runCatching { URI(url).rawPath }.getOrNull() ?: url.substringBefore('?')
        val last = path.trimEnd('/').substringAfterLast('/')
        return sanitize(runCatching { URLDecoder.decode(last.replace("+", "%2B"), "UTF-8") }.getOrDefault(last), "dosya")
    }

    fun fromDisposition(header: String?): String? {
        if (header == null) return null
        Regex("filename\\*\\s*=\\s*([\\w-]+)'[^']*'([^;]+)", RegexOption.IGNORE_CASE).find(header)?.let { m ->
            runCatching { URLDecoder.decode(m.groupValues[2].trim().trim('"').replace("+", "%2B"), m.groupValues[1]) }.getOrNull()?.let { return sanitize(it) }
        }
        return Regex("filename\\s*=\\s*(\"([^\"]+)\"|[^;]+)", RegexOption.IGNORE_CASE).find(header)
            ?.let { m -> sanitize(m.groupValues[2].ifEmpty { m.groupValues[1] }) }
    }
}

object Urls {
    private val find = Regex("https?://[^\\s<>\"']+", RegexOption.IGNORE_CASE)

    /** Paylaşılan metnin içindeki ilk bağlantı. */
    fun extract(text: String?): String? = text?.let { find.find(it)?.value?.trimEnd('.', ',', ')', ';', '!') }?.takeIf(::isValid)

    /** Metindeki bütün bağlantılar, sırasıyla ve yinelenmeden. */
    fun extractAll(text: String?): List<String> = text?.let { find.findAll(it).map { m -> m.value.trimEnd('.', ',', ')', ';', '!') }.filter(::isValid).distinct().toList() }.orEmpty()

    fun normalize(input: String): String? {
        val t = input.trim()
        extract(t)?.let { return it }
        if (t.isEmpty() || t.any(Char::isWhitespace) || "://" in t || '.' !in t) return null
        return "https://$t".takeIf(::isValid)
    }

    fun isValid(url: String): Boolean = runCatching {
        val u = java.net.URL(url)
        u.protocol.lowercase() in setOf("http", "https") && u.host.isNotEmpty() && ('.' in u.host || u.host == "localhost" || ':' in u.host)
    }.getOrDefault(false)

    fun host(url: String): String = runCatching { java.net.URL(url).host.lowercase().removePrefix("www.") }.getOrDefault("")

    fun hostIs(url: String, vararg domains: String): Boolean = host(url).let { h -> domains.any { h == it || h.endsWith(".$it") } }

    fun looksSigned(url: String): Boolean =
        Regex("[?&](expires?|exp|signature|sig|token|x-amz-expires|x-goog-expires|oe|policy)=", RegexOption.IGNORE_CASE).containsMatchIn(url)
}

/** YouTube oynatma listesi adresleri. */
object Playlists {
    private val param = Regex("[?&]list=([\\w-]+)")
    /** Bağlantıdaki listenin kimliği. Karışımlar bitmez, izleme listesi ve beğenilenler ise hesaba özeldir; onlar sayılmaz. */
    fun id(url: String): String? = if (!Urls.hostIs(url, "youtube.com", "youtu.be")) null else param.find(url)?.groupValues?.get(1)?.takeIf { l -> listOf("RD", "WL", "LL", "UL").none { l.startsWith(it) } }
    /** Bağlantı tek bir videoyu değil yalnızca listeyi gösteriyorsa kimliği. */
    fun only(url: String): String? = id(url)?.takeIf { "/playlist" in url }
    fun url(id: String) = "https://www.youtube.com/playlist?list=$id"
}

/** YouTube kanallarının topluluk gönderileri. */
object YoutubePosts {
    private val address = Regex("(?:/post/|[?&]lb=)(Ug[\\w-]{10,})")
    fun id(url: String): String? = if (Urls.hostIs(url, "youtube.com")) address.find(url)?.groupValues?.get(1) else null
}

object Format {
    fun bytes(n: Long): String {
        if (n < 1024) return "$n B"
        val units = arrayOf("KB", "MB", "GB", "TB")
        var v = n / 1024.0
        var i = 0
        while (v >= 1000 && i < units.lastIndex) { v /= 1024; i++ }
        return String.format(Locale("tr"), if (v >= 100) "%.0f %s" else "%.1f %s", v, units[i])
    }

    fun speed(bps: Long): String = "${bytes(bps)}/sn"

    fun duration(sec: Long): String {
        val h = sec / 3600; val m = sec % 3600 / 60; val s = sec % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
    }

    fun eta(sec: Long): String = when {
        sec < 60 -> "$sec sn"
        sec < 3600 -> "${sec / 60} dk ${sec % 60} sn"
        else -> "${sec / 3600} sa ${sec % 3600 / 60} dk"
    }
}
