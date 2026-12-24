package com.nova.downloader.adapters

import com.nova.downloader.analyzer.PageFetcher
import com.nova.downloader.analyzer.UniversalAnalyzer
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Serbest lisanslı deneme yayınıyla canlı m3u8 denemesi. Yalnızca NOVA_YAYIN=1 verilince çalışır. */
class LiveStreamTest {
    @Test fun `acik m3u8 yayini`() = runBlocking {
        assumeTrue(System.getenv("NOVA_YAYIN") == "1")
        val v = UniversalAnalyzer(PageFetcher(OkHttpClient()), emptySet()).analyze("https://test-streams.mux.dev/x36xhzz/x36xhzz.m3u8").videos.single()
        println("YAYIN ${v.label} canlı=${v.live} " + v.qualities.joinToString { "${it.label} [${it.selector}]" })
        assertTrue(v.qualities.size > 1 && !v.live)
    }

    /** Alt liste tek başına verilince okunan çözünürlük, ana listenin beyanıyla aynı olmalı. */
    @Test fun `okunan cozunurluk beyanla ayni`() = runBlocking {
        assumeTrue(System.getenv("NOVA_YAYIN") == "1")
        val fetcher = PageFetcher(OkHttpClient())
        var checked = 0
        for (master in listOf("https://test-streams.mux.dev/x36xhzz/x36xhzz.m3u8", "https://devstreaming-cdn.apple.com/videos/streaming/examples/img_bipbop_adv_example_fmp4/master.m3u8")) {
            val lines = fetcher.text(master).lines()
            val said = lines.mapIndexedNotNull { i, l -> if (l.startsWith("#EXT-X-STREAM-INF")) Regex("RESOLUTION=(\\d+)x(\\d+)").find(l)?.let { java.net.URL(java.net.URL(master), lines[i + 1].trim()).toString() to it.groupValues[2].toInt() } else null }.distinctBy { it.first }.take(5)
            for ((url, height) in said) {
                val m = UniversalAnalyzer(fetcher, emptySet()).analyze(url); val q = m.videos.single().qualities.single()
                println("OKUNAN ${q.label} beyan ${height}p süre ${m.durationSec} boyut ${q.sizeBytes} ${m.videos[0].label}")
                assertTrue(url, q.height == height); checked++
            }
        }
        assertTrue(checked > 5)
    }
}
