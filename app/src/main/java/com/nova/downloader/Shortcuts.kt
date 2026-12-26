package com.nova.downloader

import android.app.PendingIntent
import android.app.StatusBarManager
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.view.View
import android.widget.RemoteViews
import android.widget.Toast
import androidx.compose.ui.graphics.toArgb
import com.nova.downloader.core.Accent
import com.nova.downloader.core.SettingsRepository
import com.nova.downloader.core.ThemeMode
import com.nova.downloader.database.DownloadDao
import com.nova.downloader.engine.DownloadManager
import com.nova.downloader.engine.LiveProgress
import com.nova.downloader.engine.Notices
import com.nova.downloader.engine.Tray
import com.nova.downloader.ui.novaColors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Inject

private fun paste(c: Context) = PendingIntent.getActivity(c, 5, Intent(c, PasteActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

/** Bildirim panelindeki (Redmi'de denetim merkezi) "Zembil ile indir" düğmesi. */
class PasteTile : TileService() {
    override fun onStartListening() {
        qsTile?.apply { state = Tile.STATE_INACTIVE; if (Build.VERSION.SDK_INT >= 29) subtitle = "Kopyaladığın iner"; updateTile() }
    }
    override fun onClick() { if (isLocked) unlockAndRun(::go) else go() }
    @Suppress("DEPRECATION") @android.annotation.SuppressLint("StartActivityAndCollapseDeprecated")
    private fun go() = if (Build.VERSION.SDK_INT >= 34) startActivityAndCollapse(paste(this)) else startActivityAndCollapse(Intent(this, PasteActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

/** Ayarlardaki "ekle" düğmeleri. Telefon desteklemiyorsa elle ekleme yolu ekranda zaten yazar. */
object Shortcuts {
    private fun say(c: Context, t: String) = Toast.makeText(c.applicationContext, t, Toast.LENGTH_LONG).show()

    fun tile(c: Context) {
        if (Build.VERSION.SDK_INT < 33) return say(c, "Bu Android sürümünde düğmeyi denetim merkezinden elle eklemen gerekiyor.")
        runCatching {
            c.getSystemService(StatusBarManager::class.java).requestAddTileService(ComponentName(c, PasteTile::class.java), c.getString(R.string.kisayol), Icon.createWithResource(c, com.nova.downloader.engine.R.drawable.ic_nova_notice), c.mainExecutor) { r ->
                when (r) {
                    StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED -> say(c, "Düğme bildirim paneline eklendi.")
                    StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED -> say(c, "Düğme bildirim panelinde zaten var.")
                    StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_NOT_ADDED -> Unit
                    else -> say(c, "Telefon eklemeye izin vermedi. Düğmeyi denetim merkezinden elle ekle.")
                }
            }
        }.onFailure { say(c, "Telefon eklemeye izin vermedi. Düğmeyi denetim merkezinden elle ekle.") }
    }

    fun widget(c: Context) {
        val m = AppWidgetManager.getInstance(c)
        val asked = runCatching { m.isRequestPinAppWidgetSupported && m.requestPinAppWidget(ComponentName(c, HomeWidget::class.java), null, null) }.getOrDefault(false)
        if (!asked) say(c, "Ana ekran eklemeye izin vermedi. Widget'ı ana ekrandan elle ekle.")
    }
}

/** [progress]: 0-100; eksi değer sürdüğünü ama oranının bilinmediğini, null hiçbir şey sürmediğini gösterir. */
data class WidgetState(val text: String = IDLE, val progress: Int? = null, val accent: Accent = Accent.NAR, val theme: ThemeMode = ThemeMode.DARK) {
    companion object {
        const val IDLE = "Bağlantıyı kopyala, düğmeye bas"

        fun of(live: Map<Long, LiveProgress>, tray: Tray?, waiting: Int, accent: Accent, theme: ThemeMode): WidgetState {
            if (live.isEmpty()) return WidgetState(if (waiting > 0) "Bekleyen $waiting dosya var" else if (tray?.finished == true) tray.text() else IDLE, null, accent, theme)
            val known = live.values.mapNotNull { it.fraction }
            val what = if (live.values.all { it.ratio }) "dönüştürülüyor" else "iniyor"
            val percent = if (known.isEmpty()) -1 else (known.average() * 100).toInt()
            return WidgetState("${live.size} dosya $what" + if (percent >= 0) " · %$percent" else "", percent, accent, theme)
        }
    }
}

class HomeWidget : AppWidgetProvider() {
    override fun onUpdate(c: Context, m: AppWidgetManager, ids: IntArray) = ids.forEach { m.updateAppWidget(it, views(c, last.value)) }

    companion object {
        /** Süreç yeni açıldıysa varsayılan durumdur; [WidgetFeed] gerçek durumu hemen ardından yollar. */
        val last = MutableStateFlow(WidgetState())

        fun push(c: Context, s: WidgetState) {
            last.value = s
            val m = AppWidgetManager.getInstance(c) ?: return
            val ids = m.getAppWidgetIds(ComponentName(c, HomeWidget::class.java))
            if (ids.isNotEmpty()) m.updateAppWidget(ids, views(c, s))
        }

        fun views(c: Context, s: WidgetState): RemoteViews {
            val night = c.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
            val colors = novaColors(s.accent, s.theme == ThemeMode.DARK || s.theme == ThemeMode.SYSTEM && night, c)
            return RemoteViews(c.packageName, R.layout.widget).apply {
                setInt(R.id.zemin, "setColorFilter", colors.heroDeep.toArgb()); setInt(R.id.dugme_zemin, "setColorFilter", colors.spark.toArgb()); setInt(R.id.logo, "setColorFilter", colors.spark.toArgb())
                setTextViewText(R.id.durum, s.text)
                setViewVisibility(R.id.ilerleme, if (s.progress == null) View.GONE else View.VISIBLE)
                setProgressBar(R.id.ilerleme, 100, s.progress?.coerceAtLeast(0) ?: 0, (s.progress ?: 0) < 0)
                val open = Intent(c, MainActivity::class.java).putExtra(Notices.EXTRA_DOWNLOADS, s.progress != null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                setOnClickPendingIntent(R.id.kok, PendingIntent.getActivity(c, 6, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
                setOnClickPendingIntent(R.id.dugme, paste(c))
            }
        }
    }
}

/** Uygulama süreci açıkken widget'ı günceller. İndirme arka planda sürerken süreç de açıktır. */
class WidgetFeed @Inject constructor(private val manager: DownloadManager, private val dao: DownloadDao, private val settings: SettingsRepository) {
    fun watch(c: Context, scope: CoroutineScope) = scope.launch {
        combine(manager.live, manager.tray, dao.observeActive().map { l -> l.count { it.error == null } }.distinctUntilChanged(), settings.settings) { live, tray, waiting, s -> WidgetState.of(live, tray, waiting, s.accent, s.theme) }
            .distinctUntilChanged().conflate().collect { runCatching { HomeWidget.push(c, it) }; delay(1000) }
    }
}
