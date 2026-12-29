package com.nova.downloader.engine

import com.nova.downloader.core.FileTypes
import com.nova.downloader.core.MediaKind
import com.nova.downloader.core.Transport
import com.nova.downloader.database.DownloadEntity
import java.text.Normalizer
import java.util.Locale

/** Kayıt klasöründe duran bir dosya. */
data class Stored(val name: String, val size: Long)

/**
 * İndirilecek dosyanın klasörde zaten olup olmadığını adından anlar; indirme geçmişine bakılmaz.
 * Aynı videonun başka kalitesi, "(1)" gibi numara almış kopyası ve liste sırasıyla kaydedilmiş hâli de sayılır.
 */
object Twins {
    private val NUMBER = Regex(" ?\\(\\d{1,3}\\)$")
    private val ORDER = Regex("^\\d{2,3} - ")
    private val QUALITY = Regex("[\\[(]?(?<![\\p{L}\\p{N}])\\d{3,4}p\\d{0,3}(?![\\p{L}\\p{N}])[\\])]?", RegexOption.IGNORE_CASE)
    private val DATE = Regex("\\d{4}-\\d{2}-\\d{2}")
    private val SPACES = Regex("\\s+")

    /** [dated]: dosya adı şablonunda indirme tarihi var; başka gün inen dosya da aynı sayılır. */
    fun index(files: List<Stored>, dated: Boolean = false): Map<String, Stored> = HashMap<String, Stored>().apply {
        for (f in files) {
            val ext = ending(f.name); val stem = f.name.substringBeforeLast('.'); val g = group(ext)
            for (s in listOf(stem, stem.replace(NUMBER, ""))) key(s, dated).let { if (it.isNotEmpty()) putIfAbsent("$g:$it", f) }
        }
    }

    fun find(index: Map<String, Stored>, item: DownloadEntity, dated: Boolean = false): Stored? {
        val ext = ending(item.fileName)
        val known = item.kind == MediaKind.FILE && ext.length in 1..5 || ext in FileTypes.video || ext in FileTypes.audio || ext in FileTypes.image
        val g = when {
            item.transport == Transport.BUNDLE -> "zip"
            item.kind == MediaKind.AUDIO -> "ses"
            item.kind == MediaKind.VIDEO || item.kind == MediaKind.MOVIE -> "video"
            item.kind == MediaKind.IMAGE -> "görsel"
            else -> group(ext)
        }
        return key(if (known) item.fileName.substringBeforeLast('.') else item.fileName, dated).takeIf { it.isNotEmpty() }?.let { index["$g:$it"] }
    }

    /** Başlıktaki "#" işareti adres parçası sayılmasın diye FileTypes.extOf kullanılmaz. */
    private fun ending(name: String) = name.substringAfterLast('.', "").lowercase(Locale.ROOT)

    private fun group(ext: String) = when (ext) { in FileTypes.video -> "video"; in FileTypes.audio -> "ses"; in FileTypes.image -> "görsel"; else -> ext }

    private fun key(stem: String, dated: Boolean): String = Normalizer.normalize(stem, Normalizer.Form.NFC).replace(ORDER, "").replace(QUALITY, " ")
        .let { if (dated) it.replace(DATE, " ") else it }.replace(SPACES, " ").trim(' ', '-', '_').lowercase(Locale.ROOT)
}
