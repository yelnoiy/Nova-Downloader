package com.nova.downloader.engine

import com.nova.downloader.core.*
import org.junit.Assert.assertEquals
import org.junit.Test

class RequestsTest {
    private fun name(q: Quality, template: String = NovaSettings().videoTemplate): String {
        val s = VideoSource("a", "https://okul/yayin", "HLS yayını", Transport.YTDLP, listOf(q))
        return Requests.video(MediaAnalysis("https://okul", MediaKind.VIDEO, "Ders 1", "okul", videos = listOf(s)), VideoChoice(s, q), NovaSettings(videoTemplate = template)).fileName
    }

    @Test fun `kalite bilinmiyorsa dosya adi bozulmaz`() {
        assertEquals("Ders 1", name(Quality(0)))
        assertEquals("Ders 1", name(Quality(0), "{baslik} ({kalite})"))
        assertEquals("Ders 1", name(Quality(0), "{baslik} {kalite}"))
        assertEquals("Ders 1 [1080p]", name(Quality(1080)))
    }

    private val yt = VideoSource("a", "https://okul/v", "V", Transport.YTDLP, listOf(Quality(720, sizeBytes = 900)))
    private fun make(c: VideoChoice, s: NovaSettings = NovaSettings()) = Requests.video(MediaAnalysis("https://okul", MediaKind.VIDEO, "Ders", "okul", videos = listOf(c.source)), c, s)

    @Test fun `bolum secilince dogrudan dosya da kesilerek iner`() {
        val direct = yt.copy(transport = Transport.HTTP, qualities = listOf(Quality(720, sizeBytes = 900, directUrl = "https://okul/a.mp4")))
        val e = make(VideoChoice(direct, direct.qualities[0], clip = Clip(750, 900)))
        assertEquals(Transport.YTDLP to -1L, e.transport to e.totalBytes); assertEquals("Ders [720p] (12.30-15.00)", e.fileName)
        val o = YtOptions.fromJson(e.options); assertEquals(Triple(750L, 900L, -1L), Triple(o.start, o.end, o.sizeHint))
        assertEquals("*750-900", YtDlpTask.args(emptyMap(), o, java.io.File("x"), 1, 1, 0, null).first { it.first == "--download-sections" }.second)
        assertEquals("Ders [720p] (0.00-son)", make(VideoChoice(yt, yt.qualities[0], clip = Clip(0, null))).fileName)
    }

    @Test fun `ayardaki altyazi yalnizca gerektiginde istenir`() {
        val tr = NovaSettings(subtitle = SubtitleLang.TR)
        fun wish(c: VideoChoice, s: NovaSettings = tr) = YtOptions.fromJson(make(c, s).options).wish
        val c = VideoChoice(yt, yt.qualities[0])
        assertEquals("tr", wish(c)); assertEquals(null, wish(c, NovaSettings())); assertEquals(null, wish(c.copy(wish = false))); assertEquals(null, wish(c.copy(subtitles = listOf("en")))); assertEquals(null, wish(c.copy(audio = AudioFormat.MP3)))
        // Ses indirilirken ekranda seçili kalan altyazı istenmez; yoksa boş yere "alınamadı" denir.
        assertEquals(emptyList<String>(), YtOptions.fromJson(make(c.copy(audio = AudioFormat.MP3, subtitles = listOf("tr")), tr).options).subtitles)
    }

    @Test fun `kalitenin kendi listesi indirilir`() {
        val q = Quality(720, directUrl = "https://okul/720.m3u8", selector = "bv*+ba/b")
        val s = VideoSource("a", "https://okul/ana.m3u8", "HLS yayını", Transport.YTDLP, listOf(q))
        assertEquals("https://okul/720.m3u8", Requests.video(MediaAnalysis("https://okul", MediaKind.VIDEO, "D", "okul", videos = listOf(s)), VideoChoice(s, q), NovaSettings()).url)
    }
}
