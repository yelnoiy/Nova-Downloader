package com.nova.downloader.ui

import android.content.ClipboardManager
import android.content.Context
import com.nova.downloader.core.Urls

object Clipboard {
    fun text(c: Context): String? = c.getSystemService(ClipboardManager::class.java)?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(c)?.toString()
    /** Panodaki metinde bağlantı varsa onu, yoksa metnin kendisini verir. */
    fun link(c: Context): String? = text(c)?.let { Urls.extract(it) ?: it.trim().take(2000) }?.takeIf { it.isNotEmpty() }
}
