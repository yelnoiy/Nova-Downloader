package com.nova.downloader

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.BitmapDrawable
import android.media.MediaMetadataRetriever
import coil.ImageLoader
import coil.decode.DataSource
import coil.fetch.DrawableResult
import coil.fetch.FetchResult
import coil.fetch.Fetcher
import coil.key.Keyer
import coil.request.Options
import java.io.File

/** Telefondaki video ya da müziğin kapağı: içindeki kapak resmi, yoksa videodan bir kare. Diske yazılmaz. */
data class LocalCover(val file: File)

class LocalCoverFetcher(private val cover: LocalCover, private val options: Options) : Fetcher {
    override suspend fun fetch(): FetchResult? {
        val r = MediaMetadataRetriever()
        val picture = try {
            r.setDataSource(cover.file.path)
            r.embeddedPicture?.let { b -> BitmapFactory.decodeByteArray(b, 0, b.size) } ?: frame(r)
        } catch (e: RuntimeException) { null } finally { runCatching { r.release() } }
        return picture?.let { DrawableResult(BitmapDrawable(options.context.resources, it), true, DataSource.DISK) }
    }

    /** İlk kare çoğu videoda siyahtır; biraz ilerisine bakılır. */
    private fun frame(r: MediaMetadataRetriever): Bitmap? {
        val ms = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0
        return r.getScaledFrameAtTime(minOf(ms / 10, 3000) * 1000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, SIDE, SIDE) ?: r.getScaledFrameAtTime(-1, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, SIDE, SIDE)
    }

    object Factory : Fetcher.Factory<LocalCover> { override fun create(data: LocalCover, options: Options, imageLoader: ImageLoader) = LocalCoverFetcher(data, options) }
    object Key : Keyer<LocalCover> { override fun key(data: LocalCover, options: Options) = "kapak:${data.file.path}" }

    private companion object { const val SIDE = 640 }
}
