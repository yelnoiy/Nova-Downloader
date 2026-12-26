package com.nova.downloader

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import java.io.File

/** Etkinliğin penceresini doğrudan bir resme çizer. */
fun Activity.shot(name: String) {
    val v = window.decorView
    val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
    v.draw(Canvas(b))
    File("build/ekranlar/$name.png").apply { parentFile!!.mkdirs() }.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
}

/** Donanım çizimiyle alınan görüntü; camın bulanıklığı ve kırılması yalnızca burada görünür. */
fun Activity.glassShot(name: String, onUi: (() -> Unit) -> Unit) {
    System.setProperty("robolectric.pixelCopyRenderMode", "hardware")
    val v = window.decorView; val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888); var code = -1
    onUi { android.view.PixelCopy.request(window, b, { code = it }, android.os.Handler(android.os.Looper.getMainLooper())) }
    repeat(400) { if (code < 0) { org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle(); Thread.sleep(25) } }
    org.junit.Assert.assertEquals(android.view.PixelCopy.SUCCESS, code)
    File("build/ekranlar/$name.png").apply { parentFile!!.mkdirs() }.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
}
