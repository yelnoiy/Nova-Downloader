package com.nova.downloader.core

import kotlinx.coroutines.flow.Flow

enum class ThemeMode { DARK, LIGHT, SYSTEM }

enum class NetworkPolicy { ANY, WIFI_ONLY }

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
    val imageFolderLabel: String = ""
) {
    /** Bu türün kaydedileceği seçili klasör; boşsa İndirilenler/Zembil. */
    fun folderFor(kind: MediaKind) = if (kind == MediaKind.IMAGE || kind == MediaKind.GALLERY) imageFolderUri.ifEmpty { folderUri } else folderUri
}

interface SettingsRepository {
    val settings: Flow<NovaSettings>
    suspend fun update(transform: (NovaSettings) -> NovaSettings)
}
