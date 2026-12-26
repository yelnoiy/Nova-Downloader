package com.nova.downloader.adapters

import com.nova.downloader.core.ErrorKind
import com.nova.downloader.core.NovaException
import com.nova.downloader.core.Playlists
import com.nova.downloader.engine.CookieFile
import com.nova.downloader.engine.YtDlp
import org.json.JSONException
import org.json.JSONObject
import javax.inject.Inject

data class PlaylistItem(val index: Int, val url: String, val title: String, val author: String?, val durationSec: Long?, val thumbnail: String?, /** Doluysa indirilemez. */ val blocked: String? = null)
data class Playlist(val title: String, val author: String?, val items: List<PlaylistItem>, /** Listedeki toplam video. */ val total: Int)

/** Oynatma listesinin içindekileri, videoları tek tek açmadan okur. */
class PlaylistReader @Inject constructor(private val yt: YtDlp, private val cookies: CookieFile) {
    suspend fun read(id: String): Playlist {
        val url = Playlists.url(id)
        return parse(cookies.use(url) { file ->
            yt.run(url, buildList {
                add("--flat-playlist" to null); add("--dump-single-json" to null); add("--playlist-items" to "1:$LIMIT"); add("--no-warnings" to null); add("--socket-timeout" to "20")
                file?.let { add("--cookies" to it.path) }
            }, js = false)
        })
    }

    companion object {
        const val LIMIT = 500

        fun parse(json: String): Playlist {
            val o = try { JSONObject(json.trim().lines().last { it.startsWith("{") }) } catch (e: NoSuchElementException) { throw NovaException(ErrorKind.UNSUPPORTED, cause = e) } catch (e: JSONException) { throw NovaException(ErrorKind.UNKNOWN, "Liste okunamadı.", cause = e) }
            val a = o.optJSONArray("entries")
            val items = (0 until (a?.length() ?: 0)).mapNotNull { i ->
                val e = a!!.optJSONObject(i) ?: return@mapNotNull null
                val url = e.str("url")?.takeIf { it.startsWith("http") } ?: e.str("id")?.let { "https://www.youtube.com/watch?v=$it" } ?: return@mapNotNull null
                val title = e.str("title") ?: "Video ${i + 1}"
                val blocked = when {
                    title == "[Private video]" || e.str("availability") in setOf("private", "needs_auth") -> "Gizli video"
                    title == "[Deleted video]" -> "Silinmiş video"
                    e.str("live_status") in setOf("is_live", "is_upcoming") -> "Canlı yayın"
                    else -> null
                }
                val thumb = e.optJSONArray("thumbnails")?.let { t -> (0 until t.length()).mapNotNull { k -> t.optJSONObject(k)?.str("url") }.lastOrNull() }
                PlaylistItem(i + 1, url, title, e.str("uploader") ?: e.str("channel"), e.num("duration"), thumb, blocked)
            }
            if (items.isEmpty()) throw NovaException(ErrorKind.UNSUPPORTED, "Bu liste boş ya da gizli.")
            return Playlist(o.str("title") ?: "Oynatma listesi", o.str("uploader") ?: o.str("channel"), items, maxOf(items.size, o.num("playlist_count")?.toInt() ?: 0))
        }
    }
}
