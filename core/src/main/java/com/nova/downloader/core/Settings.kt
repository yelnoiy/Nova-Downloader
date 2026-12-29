package com.nova.downloader.core

import kotlinx.coroutines.flow.Flow

enum class ThemeMode { DARK, LIGHT, SYSTEM }

enum class NetworkPolicy { ANY, WIFI_ONLY }

/** Tarayıcının adres çubuğuna yazılan sözcüklerin arandığı yer. */
enum class SearchEngine(val label: String, val url: String) {
    GOOGLE("Google", "https://www.google.com/search?q="), YANDEX("Yandex", "https://yandex.com.tr/search/?text="),
    BING("Bing", "https://www.bing.com/search?q="), DUCKDUCKGO("DuckDuckGo", "https://duckduckgo.com/?q=")
}

/** Kaliteler tek tek sorulmadan indirilirken istenen üst sınır. */
enum class BulkQuality(val label: String, val height: Int) { BEST("En iyi", Int.MAX_VALUE), P1080("1080p", 1080), P720("720p", 720), P480("480p", 480), AUDIO("Ses (MP3)", 0) }

/** Videoyla birlikte sormadan indirilecek altyazının dili. */
enum class SubtitleLang(val label: String, val code: String) {
    NONE("Kapalı", ""), TR("Türkçe", "tr"), EN("İngilizce", "en"), DE("Almanca", "de"), FR("Fransızca", "fr"), ES("İspanyolca", "es"), AR("Arapça", "ar"), RU("Rusça", "ru");
    fun matches(lang: String) = this != NONE && (lang == code || lang.startsWith("$code-"))
}

/** Uygulamanın rengi. Duvar kâğıdı seçeneği Android 12 ve sonrasında vardır. */
enum class Accent(val label: String) { NAR("Nar"), DENIZ("Deniz"), ORMAN("Orman"), MURDUM("Mürdüm"), KEHRIBAR("Kehribar"), WALLPAPER("Duvar kâğıdı") }

data class NovaSettings(
    val maxConcurrent: Int = 3,
    val connections: Int = 8,
    /** Saniyede bayt; 0 sınırsız. */
    val speedLimit: Long = 0,
    val network: NetworkPolicy = NetworkPolicy.ANY,
    val autoResume: Boolean = true,
    val maxRetries: Int = 5,
    val notifyDone: Boolean = true,
    val theme: ThemeMode = ThemeMode.DARK,
    val videoTemplate: String = "{baslik} [{kalite}]",
    val imageTemplate: String = "{baslik}",
    /** Kullanıcının seçtiği klasör; boşsa İndirilenler/Zembil. */
    val folderUri: String = "",
    val folderLabel: String = "",
    val useSessions: Boolean = true,
    val clipboardWatch: Boolean = true,
    val autoUpdate: Boolean = true,
    val skippedVersion: Int = 0,
    /** Kapalıysa biten indirmenin kaydı tutulmaz; dosya telefonda kalır. */
    val keepHistory: Boolean = true,
    /** Görseller için ayrı klasör; boşsa [folderUri] geçerlidir. */
    val imageFolderUri: String = "",
    val imageFolderLabel: String = "",
    val search: SearchEngine = SearchEngine.GOOGLE,
    /** Paylaş menüsünden uygulama açılmadan inenlerin kalitesi. */
    val quickQuality: BulkQuality = BulkQuality.BEST,
    /** Çubukların arkasındaki içeriği büken cam görünümü. */
    val glass: Boolean = true,
    val subtitle: SubtitleLang = SubtitleLang.NONE,
    val accent: Accent = Accent.NAR,
    /** Kısayol, bağlantıda birden çok fotoğraf varsa hangilerinin ineceğini küçük bir pencerede sorar. */
    val pickPhotos: Boolean = false
) {
    /** Bu türün kaydedileceği seçili klasör; boşsa İndirilenler/Zembil. */
    fun folderFor(kind: MediaKind) = if (kind == MediaKind.IMAGE || kind == MediaKind.GALLERY) imageFolderUri.ifEmpty { folderUri } else folderUri
}

interface SettingsRepository {
    val settings: Flow<NovaSettings>
    suspend fun update(transform: (NovaSettings) -> NovaSettings)
}
