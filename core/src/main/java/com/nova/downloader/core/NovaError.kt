package com.nova.downloader.core

import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

enum class ErrorKind(val message: String, val retryable: Boolean = false) {
    INVALID_URL("Bağlantı geçerli görünmüyor. http veya https ile başlayan tam adresi yapıştır."),
    FORBIDDEN("Sunucu erişimi reddetti (403). İçerik oturum istiyor olabilir; dahili tarayıcıdan giriş yapıp yeniden dene."),
    LOGIN_REQUIRED("Bu içerik için giriş gerekiyor. Dahili tarayıcıdan kendi hesabınla giriş yapıp yeniden dene."),
    BLOCKED("Site bu gönderiyi uygulamaya vermedi. Herkese açıksa giriş yapmadan tarayıcıda aç, videoyu oynat ve \"Medyayı bul\" düğmesine bas."),
    NOT_FOUND("İçerik bulunamadı (404). Silinmiş veya taşınmış olabilir."),
    EXPIRED("Bağlantının süresi dolmuş. Sayfayı yeniden analiz edip tekrar indir."),
    RATE_LIMITED("Site çok fazla istek aldığını söylüyor (429). Biraz bekleyip yeniden dene.", true),
    SERVER("Sunucu şu an yanıt veremiyor.", true),
    TIMEOUT("Bağlantı zaman aşımına uğradı.", true),
    NETWORK("İnternet bağlantısı kesildi.", true),
    STORAGE_FULL("Telefonda yeterli boş alan yok."),
    STORAGE("Dosya indirme klasörüne yazılamadı. Ayarlardan klasörü kontrol et."),
    UNSUPPORTED("Bu sayfada indirilebilir bir medya bulunamadı. Video oynat tuşuna basınca yükleniyorsa sayfayı açıp başlat, sonra \"Medyayı bul\" düğmesine bas."),
    NO_MEDIA("Bu gönderide indirilecek fotoğraf ya da video yok."),
    DRM("Bu içerik DRM ile korunuyor. Zembil korumalı içerikleri indirmez."),
    CORRUPT("İnen dosya eksik veya bozuk.", true),
    CHANGED("Dosya sunucuda değişmiş; indirme baştan başlatılıyor.", true),
    MISSING("Kaynak dosya bulunamadı. Silinmiş ya da taşınmış olabilir."),
    NO_AUDIO("Bu videoda ses yok."),
    TOO_LONG("Bu video seçtiğin boyuta sığmayacak kadar uzun. Daha büyük bir boyut seç."),
    CONVERT("Dosya dönüştürülemedi. Bozuk ya da desteklenmeyen bir biçimde olabilir."),
    SUBTITLE("Altyazı okunamadı. SRT ya da VTT dosyası seç."),
    REVERSE_LONG("Tersten oynatma en çok 10 dakikalık kısımda çalışır. Daha kısa bir kısım seç."),
    UNKNOWN("Beklenmeyen bir hata oluştu.")
}

class NovaException(val kind: ErrorKind, val detail: String? = null, val retryAfterSec: Long? = null, cause: Throwable? = null) :
    IOException(detail ?: kind.message, cause)

object Errors {
    fun fromHttp(code: Int, retryAfter: String? = null, signedUrl: Boolean = false): NovaException {
        val kind = when (code) {
            401 -> ErrorKind.LOGIN_REQUIRED
            403 -> if (signedUrl) ErrorKind.EXPIRED else ErrorKind.FORBIDDEN
            404 -> ErrorKind.NOT_FOUND
            410 -> ErrorKind.EXPIRED
            408 -> ErrorKind.TIMEOUT
            429 -> ErrorKind.RATE_LIMITED
            in 500..599 -> ErrorKind.SERVER
            else -> ErrorKind.UNKNOWN
        }
        return NovaException(kind, "HTTP $code", retryAfter?.trim()?.toLongOrNull()?.coerceIn(1, 600))
    }

    fun from(e: Throwable): NovaException = when (e) {
        is NovaException -> e
        is SocketTimeoutException -> NovaException(ErrorKind.TIMEOUT, cause = e)
        is UnknownHostException, is ConnectException, is NoRouteToHostException, is SocketException, is SSLException ->
            NovaException(ErrorKind.NETWORK, cause = e)
        is IOException -> {
            val m = e.message.orEmpty()
            when {
                "ENOSPC" in m || "No space left" in m -> NovaException(ErrorKind.STORAGE_FULL, cause = e)
                "unexpected end of stream" in m || "stream was reset" in m -> NovaException(ErrorKind.NETWORK, cause = e)
                else -> NovaException(ErrorKind.UNKNOWN, m, cause = e)
            }
        }
        else -> NovaException(ErrorKind.UNKNOWN, e.message, cause = e)
    }

    /** yt-dlp'nin İngilizce hata çıktısını kullanıcı diline çevirir. */
    fun fromYtDlp(output: String): NovaException {
        val line = output.lines().lastOrNull { it.startsWith("ERROR") }?.removePrefix("ERROR:")?.trim() ?: output.trim().takeLast(300)
        val t = line.lowercase()
        val http = Regex("http error (\\d{3})").find(t)?.groupValues?.get(1)?.toInt()
        val kind = when {
            "drm" in t -> ErrorKind.DRM
            "unsupported url" in t || "no video" in t || "no media" in t || "requested format is not available" in t -> ErrorKind.UNSUPPORTED
            "sign in" in t || "log in" in t || "login" in t || "cookies" in t || "private" in t || "registered users" in t -> ErrorKind.LOGIN_REQUIRED
            http != null -> fromHttp(http).kind
            // Bölüm indirirken isteği FFmpeg yapar; sunucunun yanıtı onun satırlarında kalır.
            "ffmpeg exited" in t -> if ("403 Forbidden" in output) ErrorKind.FORBIDDEN else ErrorKind.NETWORK
            "timed out" in t -> ErrorKind.TIMEOUT
            "no space left" in t -> ErrorKind.STORAGE_FULL
            "is not a valid url" in t -> ErrorKind.INVALID_URL
            "unable to download" in t || "resolve" in t || "connection" in t || "unreachable" in t -> ErrorKind.NETWORK
            "unavailable" in t || "not exist" in t || "removed" in t -> ErrorKind.NOT_FOUND
            else -> ErrorKind.UNKNOWN
        }
        return NovaException(kind, line)
    }

    fun userMessage(e: NovaException): String =
        if (e.kind == ErrorKind.UNKNOWN && !e.detail.isNullOrBlank()) "${e.kind.message} (${e.detail.take(160)})" else e.kind.message
}
