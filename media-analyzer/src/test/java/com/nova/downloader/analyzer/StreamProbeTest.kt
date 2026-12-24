package com.nova.downloader.analyzer

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.*
import okio.Buffer
import org.junit.*
import org.junit.Assert.*
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

class StreamProbeTest {
    private val server = MockWebServer()
    private val files = HashMap<String, ByteArray>()
    private val probe = StreamProbe(PageFetcher(OkHttpClient()))
    private val sps720 = hex("6764001facd9405005bb011000000300100000030 3c0f1831960")
    private val sps1080 = hex("67640028acd940780227e5c04400000300040000030 0f03c60c658")

    private fun hex(s: String) = s.replace(" ", "").chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    @Before fun start() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = files[request.path!!]?.let { MockResponse().setHeader("Content-Type", "application/octet-stream").setBody(Buffer().write(it)) } ?: MockResponse().setResponseCode(404)
        }
        server.start()
    }
    @After fun stop() = server.shutdown()

    /** Ses paketi, ardından SPS'i iki pakete bölünmüş görüntü içeren TS parçası. */
    private fun ts(sps: ByteArray, packets: Int = 8): ByteArray {
        fun packet(pid: Int, start: Boolean, body: ByteArray): ByteArray {
            val fill = 184 - body.size
            val head = byteArrayOf(0x47, ((if (start) 0x40 else 0) or (pid shr 8)).toByte(), pid.toByte(), (if (fill > 0) 0x30 else 0x10).toByte())
            val pad = if (fill > 0) byteArrayOf((fill - 1).toByte()) + ByteArray(fill - 1) { if (it == 0) 0 else -1 } else ByteArray(0)
            return head + pad + body
        }
        val video = hex("000001e0000080800521000100 01") + hex("00000001 09f0 000001") + sps + hex("00000168ebecb22c 00000165") + ByteArray(40) { 0x55 }
        return packet(257, true, hex("000001c0000080800521000100 01 0000016742")) + packet(256, true, video.copyOf(28)) + packet(256, false, video.copyOfRange(28, video.size)) + ByteArray(188 * (packets - 3)) { if (it % 188 == 0) 0x47 else if (it % 188 == 3) 0x10 else 0x1f }
    }
    private fun list(vararg extra: String) = "#EXTM3U\n#EXT-X-TARGETDURATION:10\n${extra.joinToString("") { "$it\n" }}#EXTINF:10,\n/a.ts\n#EXTINF:10,\n/b.ts\n#EXTINF:5,\n/c.ts\n#EXT-X-ENDLIST\n"
    private fun read(text: String) = runBlocking { probe.read(server.url("/yayin").toString(), text, emptyMap()) }

    @Test fun `kalite listesiz yayinin cozunurlugu suresi ve boyutu`() {
        files["/a.ts"] = ts(sps720); files["/b.ts"] = ts(sps720); files["/c.ts"] = ts(sps720, 4)
        val m = read(list()); val q = m.qualities.single()
        assertEquals("720p", q.label); assertEquals(1280, q.width); assertEquals(25L, m.durationSec); assertEquals(188L * 20, q.sizeBytes)
        assertFalse(m.live)
    }

    @Test fun `standart sifreli parcadan da okunur`() {
        val key = ByteArray(16) { it.toByte() }
        val iv = ByteArray(16).also { it[15] = 7 }
        files["/k"] = key
        files["/a.ts"] = Cipher.getInstance("AES/CBC/PKCS5Padding").run { init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv)); doFinal(ts(sps1080)) }
        assertEquals(1080, read(list("#EXT-X-MEDIA-SEQUENCE:7", "#EXT-X-KEY:METHOD=AES-128,URI=\"/k\"")).qualities.single().height)
    }

    @Test fun `cozunurluk yazmayan ana liste`() {
        files["/a.ts"] = ts(sps720); files["/x.ts"] = ts(sps1080)
        files["/1.m3u8"] = list().toByteArray(); files["/2.m3u8"] = list().replace("/a.ts", "/x.ts").toByteArray()
        val m = read("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1000\n/1.m3u8\n#EXT-X-STREAM-INF:BANDWIDTH=5000\n/2.m3u8\n")
        assertEquals(listOf(1080, 720), m.qualities.map { it.height }); assertTrue(m.qualities[0].directUrl!!.endsWith("/2.m3u8"))
    }

    @Test fun `ana listede bant genisligi ve sureden boyut`() {
        files["/1.m3u8"] = list().toByteArray()
        val m = read("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=8000,RESOLUTION=1280x720\n/1.m3u8\n")
        assertEquals(25_000L, m.qualities.single().sizeBytes); assertEquals(25L, m.durationSec)
    }

    @Test fun `parca acilamazsa adresteki isaret ve bilinen bilgi kalir`() {
        val m = read(list()); assertTrue(m.qualities.isEmpty()); assertEquals(25L, m.durationSec)
        assertEquals(720, StreamProbe.heightIn("https://okul.example/ders/720p/index.m3u8")); assertNull(StreamProbe.heightIn("https://okul.example/1080/x.m3u8?q=480p"))
        assertNull(FrameSize.of(ByteArray(5000) { (it * 31).toByte() })); assertNull(FrameSize.of(ByteArray(0)))
    }
}
