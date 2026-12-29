package com.nova.downloader

import android.app.Activity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import org.junit.Assert.fail
import org.robolectric.shadows.ShadowLooper
import java.time.Duration

/** Compose'un deneme kuralı olmadan, gerçek etkinliğin üstünde arama ve dokunma. */
// Compose'un değişiklik bildirimi sürecin ilk ekranına bağlıdır; sonraki denemelerde elle yollanır.
fun idle(ms: Long = 40) { Snapshot.sendApplyNotifications(); ShadowLooper.shadowMainLooper().idleFor(Duration.ofMillis(ms)); Thread.sleep(5) }
fun until(what: () -> String, ok: () -> Boolean) { val end = System.currentTimeMillis() + 15_000; while (!ok()) { if (System.currentTimeMillis() > end) fail("Beklenen olmadı: ${what()}"); idle() } }

private fun views(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { views(v.getChildAt(it)) } else emptyList()
/** Alt pencereler kendi pencerelerinde açılır; en üstteki sonda gelir. */
private fun windows(): List<View> { val g = Class.forName("android.view.WindowManagerGlobal"); return (g.getMethod("getWindowViews").invoke(g.getMethod("getInstance").invoke(null)) as List<*>).map { it as View } }

fun SemanticsNode.says() = config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } + config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
fun Activity.nodes(sheets: Boolean = false): List<SemanticsNode> = (listOf(window.decorView) + if (sheets) windows().filter { it !== window.decorView } else emptyList())
    .flatMap { w -> views(w).filterIsInstance<RootForTest>().flatMap { r -> r.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true) } }
fun Activity.find(t: String, sheets: Boolean = false) = nodes(sheets).lastOrNull { n -> n.says().any { t in it } }
fun Activity.waitFor(t: String, sheets: Boolean = false): SemanticsNode { until({ "\"$t\" görünmeli; ekranda: ${nodes(sheets).flatMap { it.says() }}" }) { find(t, sheets) != null }; repeat(12) { idle() }; return find(t, sheets)!! }

/** Gerçek dokunuş: üstte başka bir şey varsa ona gider. */
fun Activity.touch(x: Float, y: Float) {
    val now = android.os.SystemClock.uptimeMillis()
    for ((a, d) in listOf(MotionEvent.ACTION_DOWN to 0L, MotionEvent.ACTION_UP to 30L)) { val e = MotionEvent.obtain(now, now + d, a, x, y, 0); window.decorView.dispatchTouchEvent(e); e.recycle(); idle() }
    repeat(8) { idle() }
}
fun Activity.tap(t: String) = waitFor(t).boundsInRoot.center.let { touch(it.x, it.y) }
