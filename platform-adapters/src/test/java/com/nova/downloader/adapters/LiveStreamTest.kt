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
}
