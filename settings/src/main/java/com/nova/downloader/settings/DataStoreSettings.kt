package com.nova.downloader.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.nova.downloader.core.Accent
import com.nova.downloader.core.BulkQuality
import com.nova.downloader.core.Extras
import com.nova.downloader.core.NetworkPolicy
import com.nova.downloader.core.NovaSettings
import com.nova.downloader.core.SearchEngine
import com.nova.downloader.core.SettingsRepository
import com.nova.downloader.core.SponsorPart
import com.nova.downloader.core.SubtitleLang
import com.nova.downloader.core.ThemeMode
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private val Context.store: DataStore<Preferences> by preferencesDataStore("ayarlar", ReplaceFileCorruptionHandler { emptyPreferences() })

@Singleton
class DataStoreSettings @Inject constructor(@ApplicationContext private val context: Context) : SettingsRepository {
    private object K {
        val concurrent = intPreferencesKey("maxConcurrent"); val connections = intPreferencesKey("connections"); val speed = longPreferencesKey("speedLimit")
        val network = stringPreferencesKey("network"); val resume = booleanPreferencesKey("autoResume"); val retries = intPreferencesKey("maxRetries")
        val notify = booleanPreferencesKey("notifyDone"); val theme = stringPreferencesKey("theme"); val videoT = stringPreferencesKey("videoTemplate")
        val imageT = stringPreferencesKey("imageTemplate"); val folder = stringPreferencesKey("folderUri"); val folderL = stringPreferencesKey("folderLabel")
        val sessions = booleanPreferencesKey("useSessions"); val clip = booleanPreferencesKey("clipboardWatch"); val update = booleanPreferencesKey("autoUpdate")
        val skipped = intPreferencesKey("skippedVersion"); val history = booleanPreferencesKey("keepHistory")
        val imageFolder = stringPreferencesKey("imageFolderUri"); val imageFolderL = stringPreferencesKey("imageFolderLabel"); val search = stringPreferencesKey("searchEngine")
        val quick = stringPreferencesKey("quickQuality"); val glass = booleanPreferencesKey("glass")
        val subtitle = stringPreferencesKey("subtitle"); val accent = stringPreferencesKey("accent")
        val pick = booleanPreferencesKey("pickPhotos"); val twin = booleanPreferencesKey("warnTwin")
        val popups = booleanPreferencesKey("popups"); val bar = booleanPreferencesKey("trayBar"); val groups = booleanPreferencesKey("vaultGroups")
        val sponsor = booleanPreferencesKey("sponsor"); val parts = stringSetPreferencesKey("sponsorParts"); val cover = booleanPreferencesKey("embedCover")
        val tags = booleanPreferencesKey("embedTags"); val chapters = booleanPreferencesKey("embedChapters"); val subs = booleanPreferencesKey("embedSubtitles")
    }

    override val settings: Flow<NovaSettings> = context.store.data.map(::read).distinctUntilChanged()

    override suspend fun update(transform: (NovaSettings) -> NovaSettings) {
        context.store.edit { p ->
            val s = transform(read(p))
            p[K.concurrent] = s.maxConcurrent.coerceIn(1, 10); p[K.connections] = s.connections.coerceIn(1, 16); p[K.speed] = s.speedLimit.coerceAtLeast(0)
            p[K.network] = s.network.name; p[K.resume] = s.autoResume; p[K.retries] = s.maxRetries.coerceIn(0, 20); p[K.notify] = s.notifyDone; p[K.theme] = s.theme.name
            p[K.videoT] = s.videoTemplate; p[K.imageT] = s.imageTemplate; p[K.folder] = s.folderUri; p[K.folderL] = s.folderLabel
            p[K.sessions] = s.useSessions; p[K.clip] = s.clipboardWatch; p[K.update] = s.autoUpdate; p[K.skipped] = s.skippedVersion; p[K.history] = s.keepHistory
            p[K.imageFolder] = s.imageFolderUri; p[K.imageFolderL] = s.imageFolderLabel; p[K.search] = s.search.name; p[K.quick] = s.quickQuality.name; p[K.glass] = s.glass
            p[K.subtitle] = s.subtitle.name; p[K.accent] = s.accent.name; p[K.pick] = s.pickPhotos; p[K.twin] = s.warnTwin; p[K.popups] = s.popups; p[K.bar] = s.trayBar; p[K.groups] = s.vaultGroups
            s.extras.let { e -> p[K.sponsor] = e.sponsor; p[K.parts] = e.parts.map { it.name }.toSet(); p[K.cover] = e.cover; p[K.tags] = e.tags; p[K.chapters] = e.chapters; p[K.subs] = e.subtitles }
        }
    }

    private fun read(p: Preferences): NovaSettings = NovaSettings().let { d ->
        NovaSettings(
            p[K.concurrent] ?: d.maxConcurrent, p[K.connections] ?: d.connections, p[K.speed] ?: d.speedLimit,
            NetworkPolicy.entries.firstOrNull { it.name == p[K.network] } ?: d.network, p[K.resume] ?: d.autoResume, p[K.retries] ?: d.maxRetries,
            p[K.notify] ?: d.notifyDone, ThemeMode.entries.firstOrNull { it.name == p[K.theme] } ?: d.theme, p[K.videoT] ?: d.videoTemplate,
            p[K.imageT] ?: d.imageTemplate, p[K.folder] ?: d.folderUri, p[K.folderL] ?: d.folderLabel, p[K.sessions] ?: d.useSessions,
            p[K.clip] ?: d.clipboardWatch, p[K.update] ?: d.autoUpdate, p[K.skipped] ?: d.skippedVersion, p[K.history] ?: d.keepHistory,
            p[K.imageFolder] ?: d.imageFolderUri, p[K.imageFolderL] ?: d.imageFolderLabel, SearchEngine.entries.firstOrNull { it.name == p[K.search] } ?: d.search,
            BulkQuality.entries.firstOrNull { it.name == p[K.quick] } ?: d.quickQuality, p[K.glass] ?: d.glass,
            SubtitleLang.entries.firstOrNull { it.name == p[K.subtitle] } ?: d.subtitle, Accent.entries.firstOrNull { it.name == p[K.accent] } ?: d.accent, p[K.pick] ?: d.pickPhotos,
            d.extras.let { e ->
                Extras(p[K.sponsor] ?: e.sponsor, p[K.parts]?.let { names -> SponsorPart.entries.filter { it.name in names }.toSet() } ?: e.parts, p[K.cover] ?: e.cover, p[K.tags] ?: e.tags, p[K.chapters] ?: e.chapters, p[K.subs] ?: e.subtitles)
            }, p[K.twin] ?: d.warnTwin, p[K.popups] ?: d.popups, p[K.bar] ?: d.trayBar, p[K.groups] ?: d.vaultGroups
        )
    }
}
