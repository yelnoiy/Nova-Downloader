package com.nova.downloader.adapters

import com.nova.downloader.core.NovaException
import org.junit.Assert.*
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class PlaylistTest {
    @Test fun `liste okunur gizli ve silinmis olanlar secilemez`() {
        val p = PlaylistReader.parse("""{"_type":"playlist","title":"Dersler","channel":"Hoca","playlist_count":900,"entries":[
            {"id":"a","url":"https://www.youtube.com/watch?v=a","title":"Bir","duration":61.0,"channel":"X","thumbnails":[{"url":"https://i/1"},{"url":"https://i/2"}]},
            {"id":"b","title":"[Private video]"},{"id":"c","title":"[Deleted video]"},{"id":"d","title":"Yayın","live_status":"is_live"},null]}""".replace("\n", ""))
        assertEquals("Dersler", p.title); assertEquals("Hoca", p.author); assertEquals(900, p.total)
        assertEquals(listOf(null, "Gizli video", "Silinmiş video", "Canlı yayın"), p.items.map { it.blocked })
        p.items[0].let { assertEquals(61L, it.durationSec); assertEquals("https://i/2", it.thumbnail); assertEquals("X", it.author) }; assertEquals("https://www.youtube.com/watch?v=b", p.items[1].url)
    }
    @Test fun `bos liste hata verir`() { for (j in listOf("{\"title\":\"x\",\"entries\":[]}", "", "{bozuk")) assertThrows(NovaException::class.java) { PlaylistReader.parse(j) } }

    /** NOVA_LISTE: yt-dlp'nin canlı bir listeden verdiği çıktı. */
    @Test fun `canli liste`() {
        val f = System.getenv("NOVA_LISTE"); Assume.assumeTrue(f != null)
        val p = PlaylistReader.parse(File(f!!).readText()); println("LISTE ${p.title} ${p.items.size}/${p.total} ${p.items.first()}")
        assertEquals(p.total, p.items.size); assertTrue(p.items.size > 50); assertTrue(p.items.all { "watch?v=" in it.url })
    }
}
