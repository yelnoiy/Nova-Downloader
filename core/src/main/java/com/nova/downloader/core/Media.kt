package com.nova.downloader.core

enum class MediaKind { VIDEO, MOVIE, IMAGE, GALLERY, AUDIO, FILE }

enum class Section { VIDEO, IMAGE, FILE }

val MediaKind.section: Section
    get() = when (this) {
        MediaKind.VIDEO, MediaKind.MOVIE, MediaKind.AUDIO -> Section.VIDEO
        MediaKind.IMAGE, MediaKind.GALLERY -> Section.IMAGE
        MediaKind.FILE -> Section.FILE
    }

/** Bir dosyanın nasıl taşınacağı: doğrudan HTTP, yt-dlp + FFmpeg, birden çok görselden ZIP ya da telefondaki dosyayı dönüştürme. */
enum class Transport { HTTP, YTDLP, BUNDLE, CONVERT }

enum class Container(val ext: String) { MP4("mp4"), MKV("mkv"), WEBM("webm") }

enum class AudioFormat(val ext: String) { MP3("mp3"), M4A("m4a"), AAC("aac"), FLAC("flac"), WAV("wav") }

enum class SubtitleFormat(val ext: String) { SRT("srt"), VTT("vtt") }

/** Kaynağın gerçekten sunduğu tek bir kalite. */
data class Quality(
    /** Sıralama ve etiket için kısa kenar (1080p gibi). */
    val height: Int,
    val width: Int? = null,
    val fps: Int? = null,
    val codec: String? = null,
    val sizeBytes: Long? = null,
    val sizeIsEstimate: Boolean = false,
    /** yt-dlp biçim seçicisi; doğrudan dosyada null. */
    val selector: String? = null,
    /** Doğrudan dosya ya da kalitenin kendi yayın listesi; tek adresten seçiliyorsa null. */
    val directUrl: String? = null,
    /** Yayının saniyedeki biti; boyutu süreyle hesaplamak için. */
    val bitrate: Long? = null,
    /** Kesin kaliteler henüz okunmadı; en çok bu yükseklikteki (0: en iyi) kalite istenir. */
    val upTo: Boolean = false,
    /** Boyut kesin bilinmiyorsa ölçülecek adresler (görüntü ve ayrı ses); toplamları dosyanın boyutudur. Ölçülünce boşalır. */
    val measure: List<String> = emptyList(),
    /** WebM seçilirse inecek dosyanın boyutu. */
    val webmBytes: Long? = null
) {
    val label: String get() = if (upTo) { if (height > 0) "En çok ${height}p" else "En iyi kalite" } else if (height > 0) "${height}p" else "Özgün"
}

data class SubtitleTrack(val lang: String, val name: String, val automatic: Boolean)

data class VideoSource(
    val id: String,
    val url: String,
    val label: String,
    val transport: Transport,
    val qualities: List<Quality>,
    val hasAudioOnly: Boolean = false,
    val subtitles: List<SubtitleTrack> = emptyList(),
    val headers: Map<String, String> = emptyMap(),
    val previewUrl: String? = null,
    val live: Boolean = false,
    /** Bağlantı birden çok video içeriyorsa sırası (1 tabanlı). */
    val playlistItem: Int? = null,
    val hasWebm: Boolean = false,
    /** Müzik dosyasına yazılacak parça ve sanatçı adı; bilinmiyorsa sayfanın başlığı ve yazarı kullanılır. */
    val track: String? = null,
    val artist: String? = null,
    val thumbnail: String? = null,
    /** Önizlemenin sesi ayrı dosyadaysa onun adresi. */
    val previewAudio: String? = null,
    /** Yalnızca önizlemeyi oynatırken gereken başlıklar. */
    val previewHeaders: Map<String, String> = emptyMap(),
    val durationSec: Long? = null
)

data class ImageItem(
    val url: String,
    val thumbUrl: String = url,
    val width: Int? = null,
    val height: Int? = null,
    val sizeBytes: Long? = null,
    val headers: Map<String, String> = emptyMap(),
    val fileName: String? = null
)

data class FileItem(val url: String, val name: String, val sizeBytes: Long?, val mime: String?, val headers: Map<String, String> = emptyMap())

data class MediaAnalysis(
    val pageUrl: String,
    val kind: MediaKind,
    val title: String,
    val platform: String,
    val author: String? = null,
    val thumbnail: String? = null,
    val durationSec: Long? = null,
    val videos: List<VideoSource> = emptyList(),
    val images: List<ImageItem> = emptyList(),
    val file: FileItem? = null,
    /** İndirmeler bu alt klasöre konur (örneğin sanatçı/eser). */
    val folder: String? = null,
    /** Sayfada oynatıcı izi var ama video adresi HTML'de yok; sayfa çalıştırılırsa bulunabilir. */
    val maybeVideo: Boolean = false,
    /** Yalnızca ad ve kapak biliniyor; kaliteler arkada okunuyor. */
    val pending: Boolean = false,
    /** Görseller gönderiden değil, sayfanın bütününden toplandı; aralarında ilgisiz resimler olabilir. */
    val loose: Boolean = false
)

/** Bir sitenin bağlantısını tanıyıp medya listesine çevirir. */
interface PlatformAdapter {
    val id: String
    val displayName: String
    val section: Section
    /** Canlı sitede doğrulanmadıysa arayüzde "deneysel" olarak gösterilir. */
    val verified: Boolean get() = false
    val needsLogin: Boolean get() = false
    val loginUrl: String? get() = null
    /** Büyük değer önce denenir. */
    val priority: Int get() = 0
    fun matches(url: String): Boolean
    /** Bu adresi yalnızca bu adaptör okur; bulamazsa sayfadaki ilgisiz resimler sonuç gibi gösterilmez. */
    val exclusive: Boolean get() = false
    /** Otomatik okuma olmazsa dahili tarayıcıda açılacak adres. */
    fun browserUrl(url: String): String = url
    /** Medya bulunamazsa null döner ve sıradaki yöntem denenir. */
    suspend fun analyze(url: String): MediaAnalysis?
    /** Ad ve kapağı [analyze] bitmeden gösterir; siteden hızlıca öğrenilemiyorsa null. */
    suspend fun preview(url: String): MediaAnalysis? = null
}

/** Dahili tarayıcıda açılmış oturumların çerezleri. */
interface SessionStore {
    fun cookieHeader(url: String): String?
    fun clear()
}
