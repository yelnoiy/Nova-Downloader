package com.nova.downloader.engine

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** NOVA_PYTHON: python yolu, NOVA_YTDLP: yt-dlp dosyası ya da paketinin bulunduğu klasör; verilmezse atlanır. Telefondaki betiğin aynısını bu bilgisayarda çalıştırır. */
class ReadyPythonTest {
    @get:Rule val tmp = TemporaryFolder()
    private val python = System.getenv("NOVA_PYTHON").orEmpty()
    private fun start(zip: String = System.getenv("NOVA_YTDLP").orEmpty()) = ReadyPython(python, File(tmp.root, "hazir.py"), File(zip))

    @Test fun `hazir surec siteleri okur`() {
        assumeTrue(python.isNotEmpty())
        val cache = tmp.newFolder().path
        for (u in listOf("https://www.youtube.com/watch?v=aqz-KE-bpKQ", "https://www.instagram.com/p/Chunk8-jurw/")) {
            val args = listOf("--ignore-config", "--dump-single-json", "--no-playlist", "--no-warnings", "--cache-dir", cache, u)
            fun once(wait: Long): Long { val p = start(); Thread.sleep(wait); val t = System.nanoTime(); val r = p.run(args); assertTrue(r.err, r.accepted && r.code == 0); assertTrue(JSONObject(r.out).getJSONArray("formats").length() > 0); return (System.nanoTime() - t) / 1_000_000 }
            println("TARAMA $u baştan ${once(0)} ms, hazır süreçle ${once(4000)} ms")
        }
    }

    @Test fun `hata, satirlar ve kapatma`() {
        assumeTrue(python.isNotEmpty())
        start().run(listOf("--ignore-config", "https://localhost:1/ş")).let { assertTrue(it.accepted); assertNotEquals(0, it.code); assertTrue(it.err, "ERROR" in it.err) }
        val lines = mutableListOf<String>()
        assertEquals(0, start().run(listOf("--ignore-config", "--version")) { lines += it }.code); assertEquals(1, lines.size)
        assertFalse(start(File(tmp.root, "yok").path + "x").let { p -> ProcessBuilder(python, "-c", "1").start().waitFor(); p.close(); p.run(emptyList()).accepted })
        start().let { p -> assertTrue(p.alive); p.close(); Thread.sleep(500); assertFalse(p.alive) }
    }
}
