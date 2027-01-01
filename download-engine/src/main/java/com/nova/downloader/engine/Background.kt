package com.nova.downloader.engine

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.hilt.work.HiltWorker
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.nova.downloader.core.Format
import com.nova.downloader.core.NetworkPolicy
import com.nova.downloader.core.SettingsRepository
import com.nova.downloader.core.Transport
import com.nova.downloader.database.DownloadEntity
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AndroidConnectivity @Inject constructor(@ApplicationContext private val context: Context) : Connectivity {
    override fun online(): Boolean {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        return cm.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
    }
}

@Singleton
class WorkLauncher @Inject constructor(@ApplicationContext private val context: Context, private val settings: SettingsRepository) : QueueLauncher {
    @Volatile private var policy = NetworkPolicy.ANY
    private val scope = CoroutineScope(Dispatchers.Default)

    /** Wi-Fi tercihi değişince çalışan iş yeni kısıtla yeniden başlar. */
    fun watch() {
        scope.launch {
            var first = true
            settings.settings.map { it.network }.distinctUntilChanged().collect { policy = it; if (!first) launch(); first = false }
        }
    }

    override fun launch() {
        val network = if (policy == NetworkPolicy.WIFI_ONLY) NetworkType.UNMETERED else NetworkType.CONNECTED
        val work = OneTimeWorkRequestBuilder<QueueWorker>()
            // Sistem işi sıraya koyup geciktirmesin; kotası dolduysa olağan iş olarak çalışır.
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(network).build()).build()
        WorkManager.getInstance(context).enqueueUniqueWork("nova-kuyruk", ExistingWorkPolicy.REPLACE, work)
    }

    override fun launchConvert() {
        val work = OneTimeWorkRequestBuilder<ConvertWorker>().setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST).build()
        WorkManager.getInstance(context).enqueueUniqueWork("nova-donustur", ExistingWorkPolicy.REPLACE, work)
    }
}

@HiltWorker
class QueueWorker @AssistedInject constructor(
    @Assisted context: Context, @Assisted params: WorkerParameters,
    private val manager: DownloadManager, private val notices: Notices
) : CoroutineWorker(context, params) {

    override suspend fun getForegroundInfo() = notices.foreground(emptyMap())

    override suspend fun doWork(): Result = coroutineScope {
        // Uygulama arka plandayken sistem ön plan servisine izin vermeyebilir; iş yine de çalışır.
        val foreground = runCatching { setForeground(getForegroundInfo()) }.isSuccess
        val ticker = launch {
            var last = emptyMap<Long, LiveProgress>()
            while (foreground) {
                delay(1000)
                val now = manager.live.value.filterValues { !it.ratio }
                if (now != last) { last = now; notices.updateForeground(now) }
            }
        }
        val waiting = try { manager.runQueue() } finally { ticker.cancel() }
        if (waiting) Result.retry() else Result.success()
    }
}

/** Telefondaki dosyaları MP3'e çevirir ya da küçültür; internet gerektirmez. */
@HiltWorker
class ConvertWorker @AssistedInject constructor(
    @Assisted context: Context, @Assisted params: WorkerParameters,
    private val manager: DownloadManager, private val notices: Notices
) : CoroutineWorker(context, params) {
    override suspend fun getForegroundInfo() = notices.converting(null)

    override suspend fun doWork(): Result = coroutineScope {
        val foreground = runCatching { setForeground(getForegroundInfo()) }.isSuccess
        val ticker = launch { while (foreground) { delay(1000); notices.updateConverting(manager.live.value.values.firstOrNull { it.ratio }?.fraction) } }
        try { manager.runQueue(convert = true) } finally { ticker.cancel() }
        Result.success()
    }
}

@Singleton
class Notices @Inject constructor(@ApplicationContext private val context: Context, settings: SettingsRepository) : DownloadEvents {
    private val nm = NotificationManagerCompat.from(context)
    @Volatile private var showDone = true

    init {
        nm.createNotificationChannel(NotificationChannel(ACTIVE, "Süren indirmeler", NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel(RESULT, "Biten indirmeler", NotificationManager.IMPORTANCE_DEFAULT))
        // Seçim bekleyen bildirim ekranın üstünde belirsin; yoksa gözden kaçar.
        nm.createNotificationChannel(NotificationChannel(CHOOSE, "Fotoğraf seçimi", NotificationManager.IMPORTANCE_HIGH))
        CoroutineScope(Dispatchers.Default).launch { settings.settings.collect { showDone = it.notifyDone } }
    }

    fun foreground(live: Map<Long, LiveProgress>) = ForegroundInfo(ACTIVE_ID, active(live), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)

    fun updateForeground(live: Map<Long, LiveProgress>) = post(ACTIVE_ID, active(live))

    private fun active(live: Map<Long, LiveProgress>): Notification {
        val speed = live.values.sumOf { it.speed }
        val known = live.values.mapNotNull { it.fraction }
        val percent = if (known.isEmpty()) 0 else (known.average() * 100).toInt()
        val pause = PendingIntent.getBroadcast(context, 1, Intent(context, PauseAllReceiver::class.java), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(context, ACTIVE)
            .setSmallIcon(R.drawable.ic_nova_notice)
            .setContentTitle(if (live.isEmpty()) "İndirme hazırlanıyor" else "${live.size} indirme sürüyor")
            .setContentText(if (live.isEmpty()) null else "%$percent · ${Format.speed(speed)}")
            .setProgress(100, percent, known.isEmpty())
            .setOngoing(true).setOnlyAlertOnce(true).setContentIntent(open())
            .addAction(0, "Tümünü duraklat", pause)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    override fun done(item: DownloadEntity, note: String?) { if (showDone || note != null) result(item, if (item.transport == Transport.CONVERT) "Hazır" else "İndirildi", listOfNotNull(item.fileName, note).joinToString(" · ")) }
    override fun failed(item: DownloadEntity, message: String) = result(item, "${if (item.transport == Transport.CONVERT) "Dönüştürülemedi" else "İndirilemedi"}: ${item.title}", message)

    fun converting(fraction: Float?) = ForegroundInfo(CONVERT_ID, convertNotice(fraction), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    fun updateConverting(fraction: Float?) = post(CONVERT_ID, convertNotice(fraction))
    private fun convertNotice(f: Float?) = NotificationCompat.Builder(context, ACTIVE).setSmallIcon(R.drawable.ic_nova_notice).setContentTitle("Dosya dönüştürülüyor")
        .setContentText(f?.let { "%${(it * 100).toInt()}" }).setProgress(100, ((f ?: 0f) * 100).toInt(), f == null || f == 0f).setOngoing(true).setOnlyAlertOnce(true).setContentIntent(open())
        .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE).build()

    /** Paylaşılan bağlantı okunurken gösterilen bildirim. */
    fun reading() = ForegroundInfo(READING_ID, NotificationCompat.Builder(context, ACTIVE).setSmallIcon(R.drawable.ic_nova_notice).setContentTitle("Bağlantı okunuyor")
        .setProgress(0, 0, true).setOngoing(true).setContentIntent(open()).build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)

    fun unread(url: String, message: String) = post(200_000 + (url.hashCode() and 0xffff), NotificationCompat.Builder(context, RESULT).setSmallIcon(R.drawable.ic_nova_notice)
        .setContentTitle("İndirilemedi: ${com.nova.downloader.core.Urls.host(url)}").setContentText(message).setStyle(NotificationCompat.BigTextStyle().bigText(message)).setAutoCancel(true).setContentIntent(open(false)).build())

    /** Bağlantının dosyaları kayıt klasöründe zaten var; [left] tanesi eksik olduğu için iniyor. */
    fun twin(url: String, name: String, count: Int, left: Int) {
        val again = Intent(Intent.ACTION_SEND).setClassName(context, "com.nova.downloader.QuickDownloadActivity").putExtra(Intent.EXTRA_TEXT, url).putExtra(EXTRA_AGAIN, true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val text = when { left > 0 -> "$count dosya klasöründe zaten vardı, kalan $left tanesi iniyor."; count > 1 -> "$count dosyanın hepsi klasöründe. Yeniden indirilmedi."; else -> "$name klasöründe duruyor. Yeniden indirilmedi." }
        post(twinId(url), NotificationCompat.Builder(context, RESULT).setSmallIcon(R.drawable.ic_nova_notice).setContentTitle("Bunu zaten indirdin").setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text)).setAutoCancel(true).setContentIntent(open())
            .addAction(0, "Yine de indir", PendingIntent.getActivity(context, twinId(url), again, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)).build())
    }

    /** Arkada okunan gönderide birden çok fotoğraf var; dokununca seçim penceresi açılır. */
    fun choose(links: List<String>, photos: Int, videos: Int) {
        val text = links.joinToString("\n"); val id = 400_000 + (text.hashCode() and 0xffff)
        val pick = Intent().setClassName(context, "com.nova.downloader.PasteActivity").putExtra(EXTRA_CHOOSE, text).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        post(id, NotificationCompat.Builder(context, CHOOSE).setSmallIcon(R.drawable.ic_nova_notice).setContentTitle("$photos fotoğraf bulundu" + if (videos > 0) ", $videos video" else "").setContentText("Hangilerinin ineceğini seçmek için dokun.")
            .setPriority(NotificationCompat.PRIORITY_HIGH).setAutoCancel(true).setContentIntent(PendingIntent.getActivity(context, id, pick, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)).build())
    }

    fun update(version: String) = post(2, NotificationCompat.Builder(context, RESULT).setSmallIcon(R.drawable.ic_nova_notice).setContentTitle("${com.nova.downloader.core.Brand.NAME} $version hazır")
        .setContentText("Güncellemek için uygulamayı aç.").setAutoCancel(true).setContentIntent(open(false)).build())

    private fun result(item: DownloadEntity, title: String, text: String) = post(
        1000 + (item.id % 100_000).toInt(),
        NotificationCompat.Builder(context, RESULT).setSmallIcon(R.drawable.ic_nova_notice).setContentTitle(title).setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text)).setAutoCancel(true).setContentIntent(open()).setGroup(RESULT).build()
    )

    private fun open(downloads: Boolean = true): PendingIntent {
        val intent = context.packageManager.getLaunchIntentForPackage(context.packageName) ?: Intent()
        return PendingIntent.getActivity(context, if (downloads) 0 else 2, intent.putExtra(EXTRA_DOWNLOADS, downloads), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private fun post(id: Int, n: Notification) {
        if (android.os.Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        nm.notify(id, n)
    }

    companion object {
        const val EXTRA_DOWNLOADS = "nova.indirmeler"
        const val EXTRA_AGAIN = "nova.yine"
        const val EXTRA_CHOOSE = "nova.sec"
        fun twinId(url: String) = 300_000 + (url.hashCode() and 0xffff)
        private const val ACTIVE = "aktif"
        private const val RESULT = "sonuc"
        private const val CHOOSE = "secim"
        private const val ACTIVE_ID = 1
        private const val READING_ID = 3
        private const val CONVERT_ID = 4
    }
}

@AndroidEntryPoint
class PauseAllReceiver : BroadcastReceiver() {
    @Inject lateinit var manager: DownloadManager
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        CoroutineScope(Dispatchers.Default).launch { try { manager.pauseAll() } finally { pending.finish() } }
    }
}
