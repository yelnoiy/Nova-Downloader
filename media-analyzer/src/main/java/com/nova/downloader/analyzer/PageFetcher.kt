package com.nova.downloader.analyzer

import com.nova.downloader.core.ErrorKind
import com.nova.downloader.core.Errors
import com.nova.downloader.core.Names
import com.nova.downloader.core.NovaException
import com.nova.downloader.core.Urls
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

data class Page(val url: String, val mime: String, val size: Long?, val name: String?, /** Yalnızca metin içeriklerde dolu. */ val text: String?)

@Singleton
class PageFetcher @Inject constructor(private val client: OkHttpClient) {
    /** Metin ise içeriğini (en çok 6 MB), değilse yalnızca türünü ve boyutunu alır. */
    suspend fun open(url: String, headers: Map<String, String> = emptyMap()): Page {
        val request = try {
            Request.Builder().url(url).apply { headers.forEach { (k, v) -> header(k, v) } }.build()
        } catch (e: IllegalArgumentException) { throw NovaException(ErrorKind.INVALID_URL, cause = e) }
        try {
            return client.newCall(request).runCancellable { r ->
                if (!r.isSuccessful) throw Errors.fromHttp(r.code, r.header("Retry-After"), Urls.looksSigned(url))
                val mime = r.header("Content-Type").orEmpty().substringBefore(';').trim().lowercase()
                val body = r.body!!
                // Birçok sunucu yayın listesini yanlış türle (ör. octet-stream) yollar; türe değil içeriğe bakılır.
                val textual = mime.isEmpty() || mime.startsWith("text/") || "json" in mime || "xml" in mime || "mpegurl" in mime || isManifest(body)
                val text = if (!textual) null else {
                    val s = body.source()
                    s.request(MAX_TEXT)
                    s.buffer.snapshot(minOf(s.buffer.size, MAX_TEXT).toInt()).string(body.contentType()?.charset(Charsets.UTF_8) ?: Charsets.UTF_8)
                }
                Page(r.request.url.toString(), mime, body.contentLength().takeIf { it >= 0 }, Names.fromDisposition(r.header("Content-Disposition")), text)
            }
        } catch (e: CancellationException) { throw e } catch (e: IOException) {
            currentCoroutineContext().ensureActive()
            throw Errors.from(e)
        }
    }

    /** Dosyanın [from] konumundan başlayan en çok [max] baytı. */
    suspend fun bytes(url: String, max: Int, headers: Map<String, String> = emptyMap(), from: Long = 0): ByteArray {
        val request = try {
            Request.Builder().url(url).apply { headers.forEach { (k, v) -> header(k, v) } }.header("Range", "bytes=$from-${from + max - 1}").build()
        } catch (e: IllegalArgumentException) { throw NovaException(ErrorKind.INVALID_URL, cause = e) }
        try {
            return client.newCall(request).runCancellable { r ->
                if (!r.isSuccessful) throw Errors.fromHttp(r.code)
                val s = r.body!!.source()
                if (from > 0 && r.code != 206) s.skip(from)
                s.request(max.toLong()); s.buffer.readByteArray(minOf(s.buffer.size, max.toLong()))
            }
        } catch (e: CancellationException) { throw e } catch (e: IOException) { currentCoroutineContext().ensureActive(); throw Errors.from(e) }
    }

    suspend fun text(url: String, headers: Map<String, String> = emptyMap()): String =
        open(url, headers).text ?: throw NovaException(ErrorKind.UNSUPPORTED)

    private fun isManifest(body: okhttp3.ResponseBody): Boolean {
        val s = body.source(); s.request(64)
        val start = s.buffer.snapshot(minOf(s.buffer.size, 64).toInt()).utf8().trimStart('\uFEFF', ' ', '\r', '\n')
        return start.startsWith("#EXTM3U") || start.startsWith("<MPD") || start.startsWith("<?xml")
    }

    private companion object { const val MAX_TEXT = 6L * 1024 * 1024 }
}

internal suspend fun <T> Call.runCancellable(block: suspend CoroutineScope.(Response) -> T): T = coroutineScope {
    val watcher = launch(Dispatchers.Default) { try { awaitCancellation() } finally { cancel() } }
    try { withContext(Dispatchers.IO) { execute().use { block(it) } } } finally { watcher.cancel() }
}
