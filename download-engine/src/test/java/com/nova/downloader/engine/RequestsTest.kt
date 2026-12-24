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

    @Test fun `kalitenin kendi listesi indirilir`() {
        val q = Quality(720, directUrl = "https://okul/720.m3u8", selector = "bv*+ba/b")
        val s = VideoSource("a", "https://okul/ana.m3u8", "HLS yayını", Transport.YTDLP, listOf(q))
        assertEquals("https://okul/720.m3u8", Requests.video(MediaAnalysis("https://okul", MediaKind.VIDEO, "D", "okul", videos = listOf(s)), VideoChoice(s, q), NovaSettings()).url)
    }
}
