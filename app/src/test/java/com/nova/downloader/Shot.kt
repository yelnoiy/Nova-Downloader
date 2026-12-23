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
