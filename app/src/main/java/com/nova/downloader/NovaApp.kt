package com.nova.downloader

import android.app.Application
import android.content.Context
import android.webkit.WebSettings
import androidx.hilt.work.HiltWorker
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.decode.ImageDecoderDecoder
import com.nova.downloader.core.SessionStore
import com.nova.downloader.core.SettingsRepository
import com.nova.downloader.engine.DownloadManager
import com.nova.downloader.engine.Notices
import com.nova.downloader.engine.WorkLauncher
import com.nova.downloader.engine.YtDlp
import com.nova.downloader.settings.DataStoreSettings
import com.nova.downloader.settings.UpdateConfig
import com.nova.downloader.settings.Updater
import dagger.Binds
import dagger.Lazy
import dagger.Module
import dagger.Provides
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.InstallIn
import dagger.hilt.android.HiltAndroidApp
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

@HiltAndroidApp
class NovaApp : Application(), Configuration.Provider, ImageLoaderFactory {
    @Inject lateinit var workers: HiltWorkerFactory
    @Inject lateinit var client: Lazy<OkHttpClient>
    @Inject lateinit var manager: DownloadManager
    @Inject lateinit var launcher: WorkLauncher
    @Inject lateinit var yt: YtDlp
    @Inject lateinit var widgets: WidgetFeed

    override val workManagerConfiguration get() = Configuration.Builder().setWorkerFactory(workers).build()

    override fun newImageLoader() = ImageLoader.Builder(this).callFactory { client.get() }.components { add(ImageDecoderDecoder.Factory()); add(LocalCoverFetcher.Key); add(LocalCoverFetcher.Factory) }.build()

    override fun onCreate() {
        super.onCreate()
        launcher.watch()
        // 2.0.9'da kaldırılan fotoğraf baloncuğundan kalanlar.
        getSystemService(android.app.NotificationManager::class.java).deleteNotificationChannel("toplayici")
        java.io.File(filesDir, "toplanan.json").delete()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        scope.launch { manager.recover() }
        widgets.watch(this, scope)
        CoroutineScope(Dispatchers.IO).launch { try { yt.prepare() } catch (_: Exception) { /* İlk kullanımda yeniden denenir ve hata orada gösterilir. */ } }
        val daily = PeriodicWorkRequestBuilder<UpkeepWorker>(1, TimeUnit.DAYS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).setRequiresBatteryNotLow(true).build()).build()
        WorkManager.getInstance(this).enqueueUniquePeriodicWork("nova-bakim", ExistingPeriodicWorkPolicy.KEEP, daily)
        // APK'daki yt-dlp zamanla eskir; ilk açılışta ve günler sonra Wi-Fi beklemeden yenilenir (yaklaşık 3 MB).
        if (yt.stale()) WorkManager.getInstance(this).enqueueUniqueWork("nova-altyapi", ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<UpkeepWorker>().setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build())
    }
}

/** Günde bir kez Wi-Fi'da yeni sürüme bakar ve yt-dlp'yi günceller. */
@HiltWorker
class UpkeepWorker @AssistedInject constructor(
    @Assisted context: Context, @Assisted params: WorkerParameters,
    private val updater: Updater, private val yt: YtDlp, private val settings: SettingsRepository, private val notices: Notices
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val s = settings.settings.first()
        if (!s.autoUpdate) return Result.success()
        try { yt.update() } catch (_: IOException) { /* yarın yeniden denenir */ }
        try { if (updater.enabled) updater.check()?.takeIf { it.versionCode != s.skippedVersion }?.let { notices.update(it.versionName) } } catch (_: IOException) { }
        return Result.success()
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class AppModule {
    @Binds abstract fun settings(x: DataStoreSettings): SettingsRepository

    companion object {
        @Provides fun updateConfig() = UpdateConfig(BuildConfig.UPDATE_URL, BuildConfig.VERSION_CODE, BuildConfig.VERSION_NAME)

        @Provides @Singleton fun client(@ApplicationContext c: Context, sessions: SessionStore): OkHttpClient {
            val agent by lazy { runCatching { WebSettings.getDefaultUserAgent(c) }.getOrDefault("Mozilla/5.0 (Linux; Android) Zembil/${BuildConfig.VERSION_NAME}") }
            return OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS)
                // Ağ katmanında çalıştığı için yönlendirmelerde her sunucu yalnızca kendi çerezini alır.
                .addNetworkInterceptor(Interceptor { chain ->
                    val r = chain.request(); val b = r.newBuilder()
                    if (r.header("User-Agent")?.startsWith("okhttp") != false) b.header("User-Agent", agent)
                    if (r.header("Cookie") == null) sessions.cookieHeader(r.url.toString())?.let { b.header("Cookie", it) }
                    chain.proceed(b.build())
                }).build()
        }
    }
}
