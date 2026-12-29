package com.nova.downloader.engine

import com.nova.downloader.core.ErrorKind
import com.nova.downloader.core.MediaKind
import com.nova.downloader.core.NovaException
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

/** Düzenlemeden çıkacak dosyanın biçimi. */
enum class EditOutput(val ext: String, val label: String, val kind: MediaKind) {
    MP4("mp4", "MP4", MediaKind.VIDEO), MKV("mkv", "MKV", MediaKind.VIDEO), WEBM("webm", "WebM", MediaKind.VIDEO),
    MP3("mp3", "MP3", MediaKind.AUDIO), M4A("m4a", "M4A", MediaKind.AUDIO), WAV("wav", "WAV", MediaKind.AUDIO), FLAC("flac", "FLAC", MediaKind.AUDIO),
    GIF("gif", "GIF", MediaKind.IMAGE), JPG("jpg", "Fotoğraf", MediaKind.IMAGE);
    val video get() = kind == MediaKind.VIDEO
    val audio get() = kind == MediaKind.AUDIO
}

enum class Turn(val label: String, val degrees: Int) {
    NONE("Olduğu gibi", 0), RIGHT("Sağa 90°", 90), LEFT("Sola 90°", -90), HALF("180°", 180);
    val quarter get() = this == RIGHT || this == LEFT
}

/** Görüntünün en boy oranı. */
enum class Aspect(val label: String, val ratio: Double?) { ORIGINAL("Özgün", null), TALL("9:16", 9 / 16.0), SQUARE("1:1", 1.0), PORTRAIT("4:5", 4 / 5.0), WIDE("16:9", 16 / 9.0) }

/** Kenarlardan kesilecek yüzdeler; döndürülmüş görüntüye uygulanır. */
data class Crop(val left: Int = 0, val top: Int = 0, val right: Int = 0, val bottom: Int = 0) { val none get() = left + top + right + bottom == 0 }

/** Bir dosyanın kullanılacak kısmı, milisaniye olarak; [end] boşsa sonuna kadar. */
data class Piece(val uri: String, val name: String = "", val start: Long = 0, val end: Long? = null) { val whole get() = start == 0L && end == null }

data class Extra(val uri: String, val name: String)

/** Düzenleme ekranındaki seçimler; veritabanında JSON olarak durur. Sıra: birleştir, döndür, kırp, hızlandır, tersine çevir, müzik ekle. */
data class EditOptions(
    val output: EditOutput = EditOutput.MP4,
    /** Art arda eklenecek kısımlar. Aynı dosya birden çok kez bulunabilir. */
    val pieces: List<Piece> = emptyList(),
    /** Yeniden işlemeden keser: çok hızlıdır ama kısım birkaç saniye erken başlayabilir. */
    val quick: Boolean = false,
    val turn: Turn = Turn.NONE, val mirror: Boolean = false, val flip: Boolean = false,
    val crop: Crop = Crop(), val aspect: Aspect = Aspect.ORIGINAL,
    /** true: oran için kenarlar kesilmez, siyah boşluk eklenir. */
    val pad: Boolean = false,
    /** Kısa kenarın en çok kaç piksel olacağı; boşsa özgün. */
    val side: Int? = null,
    /** Yüzde olarak hız. */
    val speed: Int = 100, val reverse: Boolean = false,
    /** Yüzde olarak özgün sesin düzeyi; 0 sessiz. */
    val volume: Int = 100, val music: Extra? = null, val musicVolume: Int = 60,
    val subtitle: Extra? = null,
    /** true: altyazı görüntüye işlenir, false: açılıp kapanabilen ayrı altyazı olur. */
    val burn: Boolean = false
) {
    /** Görüntü olduğu gibi kalıyor. */
    val samePicture get() = pieces.size == 1 && turn == Turn.NONE && !mirror && !flip && crop.none && aspect == Aspect.ORIGINAL && side == null && speed == 100 && !reverse && !(burn && subtitle != null)
    /** Ses olduğu gibi kalıyor. */
    val sameSound get() = pieces.size == 1 && speed == 100 && !reverse && volume == 100 && music == null

    fun json(): JSONObject = JSONObject().put("output", output.name).put("quick", quick).put("turn", turn.name).put("mirror", mirror).put("flip", flip)
        .put("pieces", JSONArray(pieces.map { JSONObject().put("uri", it.uri).put("name", it.name).put("start", it.start).putOpt("end", it.end) }))
        .put("crop", JSONArray(listOf(crop.left, crop.top, crop.right, crop.bottom))).put("aspect", aspect.name).put("pad", pad).putOpt("side", side)
        .put("speed", speed).put("reverse", reverse).put("volume", volume).put("musicVolume", musicVolume).put("burn", burn)
        .putOpt("music", music?.json()).putOpt("subtitle", subtitle?.json())

    companion object {
        private fun Extra.json() = JSONObject().put("uri", uri).put("name", name)
        private fun JSONObject.extra(k: String) = optJSONObject(k)?.let { Extra(it.getString("uri"), it.optString("name")) }

        fun from(o: JSONObject) = EditOptions(
            output = EditOutput.valueOf(o.optString("output", "MP4")),
            pieces = o.optJSONArray("pieces")?.let { a -> List(a.length()) { a.getJSONObject(it).let { p -> Piece(p.getString("uri"), p.optString("name"), p.optLong("start"), if (p.has("end")) p.getLong("end") else null) } } }.orEmpty(),
            quick = o.optBoolean("quick"), turn = Turn.valueOf(o.optString("turn", "NONE")), mirror = o.optBoolean("mirror"), flip = o.optBoolean("flip"),
            crop = o.optJSONArray("crop")?.let { Crop(it.optInt(0), it.optInt(1), it.optInt(2), it.optInt(3)) } ?: Crop(),
            aspect = Aspect.valueOf(o.optString("aspect", "ORIGINAL")), pad = o.optBoolean("pad"), side = if (o.has("side")) o.getInt("side") else null,
            speed = o.optInt("speed", 100), reverse = o.optBoolean("reverse"), volume = o.optInt("volume", 100),
            music = o.extra("music"), musicVolume = o.optInt("musicVolume", 60), subtitle = o.extra("subtitle"), burn = o.optBoolean("burn")
        )
    }
}

/** FFmpeg'e verilecek bir girdi: dosya ve saniye olarak kısmı. */
class EditInput(val file: File, val facts: MediaFacts, val start: Double, val length: Double, /** Sonu da kesiliyor. */ val cut: Boolean)

/** Düzenleme seçimlerini FFmpeg komutlarına çevirir. */
object EditArgs {
    /** Tersten oynatma ve GIF için en uzun süre, saniye. */
    const val REVERSE_MAX = 600
    const val GIF_MAX = 60
    private const val SOUND = "aresample=48000:async=1:first_pts=0,aformat=sample_fmts=fltp:channel_layouts=stereo"
    /** Süzgeç yazımında ondalık ayırıcı her dilde noktadır. */
    private fun n(v: Double) = String.format(Locale.ROOT, "%.3f", v)

    fun inputs(l: List<EditInput>) = l.flatMap { x -> (if (x.start > 0) listOf("-ss", n(x.start)) else emptyList()) + (if (x.cut) listOf("-t", n(x.length)) else emptyList()) + listOf("-i", x.file.path) }

    /** Sonucun eni ve boyu; birleştirilen bütün kısımlar ilk kısmın çerçevesine oturtulur. */
    fun canvas(f: MediaFacts, o: EditOptions): Pair<Int, Int> {
        var w = f.width?.toDouble() ?: throw NovaException(ErrorKind.CONVERT); var h = f.height?.toDouble() ?: throw NovaException(ErrorKind.CONVERT)
        if (f.turned != o.turn.quarter) { val t = w; w = h; h = t }
        w *= (100 - o.crop.left - o.crop.right) / 100.0; h *= (100 - o.crop.top - o.crop.bottom) / 100.0
        // Boşluk eklerken çerçeve büyür, keserken küçülür.
        o.aspect.ratio?.let { r -> if ((w / h > r) == o.pad) h = w / r else w = h * r }
        val scale = minOf(1.0, (o.side ?: Int.MAX_VALUE) / minOf(w, h), if (o.reverse) 1080 / minOf(w, h) else 1.0)
        fun even(v: Double) = (Math.round(v * scale / 2) * 2).toInt().coerceAtLeast(2)
        return even(w) to even(h)
    }

    /** Döndürme, aynalama ve kırpma. FFmpeg, telefonun yan çektiği videoyu buraya gelmeden kendisi düzeltir. */
    private fun picture(o: EditOptions): List<String> = buildList {
        when (o.turn) { Turn.RIGHT -> add("transpose=1"); Turn.LEFT -> add("transpose=2"); Turn.HALF -> { add("hflip"); add("vflip") }; Turn.NONE -> Unit }
        if (o.mirror) add("hflip")
        if (o.flip) add("vflip")
        val c = o.crop
        if (!c.none) add("crop=iw*${n((100 - c.left - c.right) / 100.0)}:ih*${n((100 - c.top - c.bottom) / 100.0)}:iw*${n(c.left / 100.0)}:ih*${n(c.top / 100.0)}")
        val r = o.aspect.ratio
        if (r != null && !o.pad) { val s = String.format(Locale.ROOT, "%.6f", r); add("crop='min(iw,ih*$s)':'min(ih,iw/$s)'") }
    }

    private fun fit(size: Pair<Int, Int>, pad: Boolean): List<String> = size.let { (w, h) ->
        (if (pad) listOf("scale=$w:$h:force_original_aspect_ratio=decrease:force_divisible_by=2", "pad=$w:$h:(ow-iw)/2:(oh-ih)/2") else listOf("scale=$w:$h")) + "setsar=1"
    }

    /** atempo en az yarı hıza iner; daha yavaşı art arda uygulanır. */
    fun tempo(speed: Int): List<String> = buildList {
        var s = speed / 100.0
        while (s < .5) { add("atempo=0.5"); s /= .5 }
        while (s > 2) { add("atempo=2.0"); s /= 2 }
        if (s != 1.0) add("atempo=${n(s)}")
    }

    /** Kısımları birleştirip görüntüyü "[v]", sesi "[a]" olarak veren süzgeç. [burn]: görüntüye işlenecek altyazı ve yazı tipinin klasörü. */
    fun graph(l: List<EditInput>, o: EditOptions, picture: Boolean, sound: Boolean, burn: Pair<File, File>? = null): String {
        val parts = mutableListOf<String>(); val many = l.size > 1
        val size = if (picture) canvas(l[0].facts, o) else null
        l.forEachIndexed { i, x ->
            if (picture) parts += "[$i:v:0]" + (picture(o) + fit(size!!, many || o.pad) + (if (many) listOf("fps=30") else emptyList()) + "format=yuv420p").joinToString(",") + "[v$i]"
            // Sessiz kısmın yerini sessizlik tutar; yoksa sonraki kısımların sesi öne kayar.
            if (sound) parts += if (x.facts.hasAudio) "[$i:a:0]$SOUND[a$i]" else "anullsrc=r=48000:cl=stereo,atrim=duration=${n(x.length)},aformat=sample_fmts=fltp:channel_layouts=stereo[a$i]"
        }
        if (many) parts += l.indices.joinToString("") { i -> (if (picture) "[v$i]" else "") + if (sound) "[a$i]" else "" } + "concat=n=${l.size}:v=${if (picture) 1 else 0}:a=${if (sound) 1 else 0}" + (if (picture) "[vb]" else "") + if (sound) "[ab]" else ""
        if (picture) parts += (if (many) "[vb]" else "[v0]") + (listOfNotNull(
            if (o.speed != 100) "setpts=PTS*${n(100.0 / o.speed)}" else null, if (o.speed != 100 || o.reverse) "fps=30" else null,
            burn?.let { (file, fonts) -> "subtitles=filename='${path(file)}':fontsdir='${path(fonts)}':force_style='FontName=Roboto'" }
        ) + "format=yuv420p").joinToString(",") + "[v]"
        if (sound) parts += (if (many) "[ab]" else "[a0]") + (tempo(o.speed) + "volume=${n(o.volume / 100.0)}" +
            // Görüntü de varsa ses ayrı adımda çevrilir.
            (if (o.reverse && !picture) listOf("aformat=sample_fmts=s16", "areverse") else emptyList())).joinToString(",") + "[a]"
        return parts.joinToString(";")
    }

    private fun path(f: File) = f.path.replace('\\', '/').replace(":", "\\:")

    /** Müziği videonun süresine göre döndürüp sonda kısar; özgün ses varsa ikisini karıştırır. Sonuç "[son]". */
    fun music(index: Int, volume: Int, seconds: Double, sound: Boolean): String {
        val fade = minOf(2.0, seconds / 4)
        val m = "[$index:a:0]$SOUND,volume=${n(volume / 100.0)},atrim=duration=${n(seconds)},afade=t=out:st=${n(seconds - fade)}:d=${n(fade)}"
        return if (sound) "$m[muzik];[a][muzik]amix=inputs=2:duration=longest:dropout_transition=0:normalize=0[son]" else "$m[son]"
    }

    fun videoCodec(o: EditOutput): List<String> = if (o == EditOutput.WEBM) listOf("-c:v", "libvpx-vp9", "-b:v", "0", "-crf", "33", "-deadline", "realtime", "-cpu-used", "6", "-row-mt", "1", "-pix_fmt", "yuv420p", "-fpsmax", "60")
        else listOf("-c:v", "libx264", "-preset", "veryfast", "-crf", "20", "-pix_fmt", "yuv420p", "-fpsmax", "60")

    fun audioCodec(o: EditOutput): List<String> = when (o) {
        EditOutput.MP3 -> listOf("-c:a", "libmp3lame", "-q:a", "2")
        EditOutput.WAV -> listOf("-c:a", "pcm_s16le")
        EditOutput.FLAC -> listOf("-c:a", "flac", "-sample_fmt", "s16")
        EditOutput.WEBM -> listOf("-c:a", "libopus", "-b:a", "128k")
        else -> listOf("-c:a", "aac", "-b:a", "192k")
    }

    fun subtitleCodec(o: EditOutput) = when (o) { EditOutput.MKV -> "srt"; EditOutput.WEBM -> "webvtt"; else -> "mov_text" }

    /** Biçime özgü son ayarlar. */
    fun container(o: EditOutput): List<String> = if (o == EditOutput.MP4 || o == EditOutput.M4A) listOf("-movflags", "+faststart") else emptyList()

    const val GIF = "[v]fps=12,scale='min(480,iw)':-2:flags=lanczos"

    /** Tek kare. Görüntü yalnızca döndürülür, kırpılır ve boyutlandırılır. */
    fun frame(x: EditInput, o: EditOptions, to: File): List<String> = listOf("-ss", n(x.start), "-i", x.file.path, "-frames:v", "1", "-an", "-sn",
        "-vf", (picture(o) + fit(canvas(x.facts, o), o.pad)).joinToString(","), "-q:v", "2", "-update", "1", to.path)
}
