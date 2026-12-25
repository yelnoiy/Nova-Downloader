package com.nova.downloader.browser

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import androidx.core.app.ServiceCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nova.downloader.analyzer.AnalysisSession
import com.nova.downloader.analyzer.BasketState
import com.nova.downloader.analyzer.ImageBasket
import com.nova.downloader.core.SettingsRepository
import com.nova.downloader.core.ThemeMode
import com.nova.downloader.core.Urls
import com.nova.downloader.ui.Clipboard
import com.nova.downloader.ui.Ink
import com.nova.downloader.ui.NovaTheme
import com.nova.downloader.ui.Straw
import com.nova.downloader.ui.StrawShade
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Inject
import kotlin.math.abs

object Bubble {
    fun allowed(c: Context) = Settings.canDrawOverlays(c)
    /** Yalnızca ekranda bir Zembil penceresi varken çağrılır; Android arkadan başlatmaya izin vermez. */
    fun show(c: Context): Boolean = allowed(c) && runCatching { c.startService(Intent(c, BubbleService::class.java)) }.getOrNull() != null
    fun openApp(c: Context) { c.packageManager.getLaunchIntentForPackage(c.packageName)?.let { c.startActivity(it) } }
}

/** Baloncuğu diğer uygulamaların üzerinde tutar. Ekranı ya da diğer uygulamaların içini okumaz. */
@AndroidEntryPoint
class BubbleService : Service() {
    @Inject lateinit var basket: ImageBasket
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var view: BubbleView? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        try {
            ServiceCompat.startForeground(this, NOTICE, notice(), if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0)
            view = BubbleView(this, { open(false) }, { open(true) }).also { it.attach() }
        } catch (e: RuntimeException) { stopSelf(); return }
        basket.turn(true); basket.bubble(true)
        scope.launch { basket.state.collect { s -> if (s.on) view?.show(s) else stopSelf() } }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) basket.turn(false)
        return START_NOT_STICKY
    }
    override fun onConfigurationChanged(c: Configuration) { super.onConfigurationChanged(c); view?.settle() }
    override fun onDestroy() { scope.cancel(); view?.detach(); view = null; basket.bubble(false); super.onDestroy() }

    private fun open(menu: Boolean) {
        runCatching { startActivity(Intent(this, CollectActivity::class.java).putExtra(CollectActivity.MENU, menu).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION or Intent.FLAG_ACTIVITY_CLEAR_TASK)) }
    }

    private fun notice(): Notification {
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(CHANNEL, "Fotoğraf toplama baloncuğu", NotificationManager.IMPORTANCE_LOW))
        val menu = PendingIntent.getActivity(this, 30, Intent(this, CollectActivity::class.java).putExtra(CollectActivity.MENU, true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 31, Intent(this, BubbleService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL).setSmallIcon(android.R.drawable.ic_menu_gallery).setContentTitle("Fotoğraf toplama açık")
            .setContentText("Sayfanın bağlantısını kopyala, baloncuğa dokun.").setContentIntent(menu).setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Kapat", stop).build()).build()
    }

    private companion object { const val NOTICE = 30; const val CHANNEL = "toplayici"; const val STOP = "kapat" }
}

/** Compose burada kullanılamaz: servis penceresinin yaşam döngüsü sahibi yoktur. */
@SuppressLint("ViewConstructor")
internal class BubbleView(context: Context, private val onTap: () -> Unit, private val onHold: () -> Unit) : View(context) {
    private val wm = context.getSystemService(WindowManager::class.java)
    private val dp = resources.displayMetrics.density
    private val size = (64 * dp).toInt()
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Straw.toArgb(); setShadowLayer(4 * dp, 0f, 2 * dp, 0x66000000) }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Ink.toArgb(); style = Paint.Style.STROKE; strokeWidth = 4 * dp; strokeCap = Paint.Cap.ROUND }
    private val rim = Paint(ring).apply { color = StrawShade.toArgb() }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Ink.toArgb(); textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD }
    private val at = WindowManager.LayoutParams(size, size, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT).apply { gravity = Gravity.TOP or Gravity.START }
    private var state = BasketState()
    internal var text = "0"; private set
    private var flash: Runnable? = null
    private var held = false
    private val hold = Runnable { held = true; performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS); onHold() }
    private var fromX = 0f; private var fromY = 0f; private var startX = 0; private var startY = 0; private var dragging = false

    fun attach() { val m = resources.displayMetrics; at.x = m.widthPixels - size; at.y = m.heightPixels / 3; wm.addView(this, at) }
    fun detach() { flash?.let(::removeCallbacks); removeCallbacks(hold); runCatching { wm.removeView(this) } }
    /** Baloncuk kenara yaslanır, ekran dönünce dışarıda kalmaz. */
    fun settle() {
        val m = resources.displayMetrics
        at.x = if (at.x + size / 2 < m.widthPixels / 2) 0 else m.widthPixels - size
        at.y = at.y.coerceIn(0, (m.heightPixels - size).coerceAtLeast(0)); move()
    }
    private fun move() { runCatching { wm.updateViewLayout(this, at) } }

    fun show(s: BasketState) {
        val news = s.last.takeIf { it !== state.last }
        state = s
        contentDescription = "Fotoğraf topla, ${s.items.size} fotoğraf var"
        if (news != null) {
            text = if (news.error != null) "!" else if (news.added == 0) "yok" else "+${news.added}"
            flash?.let(::removeCallbacks)
            flash = Runnable { flash = null; text = "${state.items.size}"; invalidate() }.also { postDelayed(it, 2500) }
        } else if (flash == null) text = "${s.items.size}"
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val c = size / 2f; val r = c - 6 * dp
        canvas.drawCircle(c, c, r, fill)
        canvas.drawCircle(c, c, r - 4 * dp, rim)
        if (state.busy > 0) { canvas.drawArc(c - r + 4 * dp, c - r + 4 * dp, c + r - 4 * dp, c + r - 4 * dp, (System.currentTimeMillis() % 1000) * .36f, 90f, false, ring); postInvalidateOnAnimation() }
        label.textSize = (if (text.length > 3) 14 else 18) * dp
        canvas.drawText(text, c, c - (label.ascent() + label.descent()) / 2, label)
    }

    override fun performClick(): Boolean { super.performClick(); onTap(); return true }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { fromX = e.rawX; fromY = e.rawY; startX = at.x; startY = at.y; dragging = false; held = false; postDelayed(hold, ViewConfiguration.getLongPressTimeout().toLong()) }
            MotionEvent.ACTION_MOVE -> {
                val dx = e.rawX - fromX; val dy = e.rawY - fromY
                if (!dragging && !held && (abs(dx) > slop || abs(dy) > slop)) { dragging = true; removeCallbacks(hold) }
                if (dragging) { at.x = startX + dx.toInt(); at.y = startY + dy.toInt(); move() }
            }
            MotionEvent.ACTION_UP -> { removeCallbacks(hold); if (dragging) settle() else if (!held) performClick() }
            MotionEvent.ACTION_CANCEL -> { removeCallbacks(hold); if (dragging) settle() }
        }
        return true
    }
}

/** Baloncuğa dokununca panodaki bağlantıyı, Paylaş menüsünden gelince paylaşılan bağlantıyı toplatır. */
@AndroidEntryPoint
class CollectActivity : ComponentActivity() {
    @Inject lateinit var basket: ImageBasket
    @Inject lateinit var session: AnalysisSession
    @Inject lateinit var settings: SettingsRepository
    private var menu by mutableStateOf(false)
    private var waiting = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        when {
            intent.action == Intent.ACTION_SEND && savedInstanceState == null -> {
                val url = Urls.extract(intent.getStringExtra(Intent.EXTRA_TEXT))
                if (url == null) { say("Paylaşılan metinde bağlantı yok."); finish(); return }
                basket.collect(url)
                // Baloncuk yoksa arama bitmeden Android uygulamayı uyutabilir; o zaman pencere açık kalır.
                if (basket.state.value.bubble || Bubble.show(this)) { say("Fotoğraflar aranıyor"); finish(); return }
                menu = true
            }
            intent.getBooleanExtra(MENU, false) || savedInstanceState != null -> menu = true
            else -> waiting = true
        }
        setContent {
            val theme by settings.settings.map { it.theme }.collectAsStateWithLifecycle(ThemeMode.DARK)
            val state by basket.state.collectAsStateWithLifecycle()
            val collecting = rememberCollecting(basket)
            if (menu) NovaTheme(theme) {
                CollectWindow(::finish) { BasketPanel(state, ::pick, { basket.collect(it) }, basket::clear, { on -> collecting(on); if (!on) finish() }) }
            }
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus || !waiting) return
        waiting = false
        val url = Urls.extract(Clipboard.text(this))
        // Aynı bağlantı yeniden taranmaz; ikinci dokunuş listeyi açar.
        if (url != null && url != basket.lastLink) { basket.collect(url); finish() } else menu = true
    }

    private fun pick() { session.collected(basket.state.value.items); Bubble.openApp(this); finish() }
    private fun say(text: String) = Toast.makeText(applicationContext, text, Toast.LENGTH_SHORT).show()

    companion object { const val MENU = "menu" }
}

/** Diğer uygulamanın üstünde, altta duran pencere; dışına dokununca kapanır. */
@Composable
fun CollectWindow(onClose: () -> Unit, content: @Composable () -> Unit) = Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .5f)).clickable(null, null, onClick = onClose).safeDrawingPadding().padding(16.dp), Alignment.BottomCenter) {
    Box(Modifier.widthIn(max = 520.dp).verticalScroll(rememberScrollState()).clickable(null, null) {}) { content() }
}
