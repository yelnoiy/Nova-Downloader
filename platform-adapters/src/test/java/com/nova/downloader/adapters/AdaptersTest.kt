package com.nova.downloader.adapters

import com.nova.downloader.analyzer.PageFetcher
import com.nova.downloader.core.*
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.*
import org.junit.*
import org.junit.Assert.*

/** Örnek yanıtlar sitelerin bilinen biçimlerine göre yazılmıştır; canlı sitelere istek atmaz. */
class AdaptersTest {
    private val server = MockWebServer()
    private val pages = HashMap<String, String>()
    private val seen = mutableListOf<RecordedRequest>()
    private val f = PageFetcher(OkHttpClient())
    private val base get() = server.url("/").toString().trimEnd('/')

    @Before fun start() {
        server.dispatcher = object : Dispatcher() { override fun dispatch(request: RecordedRequest): MockResponse { seen += request; return pages[request.path!!.substringBefore('?')]?.let { MockResponse().setHeader("Content-Type", "application/json").setBody(it) } ?: MockResponse().setResponseCode(403) } }
        server.start()
    }
    @After fun stop() = server.shutdown()

    @Test fun `pixiv kimligi butun bicimlerde bulunur`() {
        for (u in listOf("https://www.pixiv.net/en/artworks/153289809", "https://www.pixiv.net/artworks/153289809#1", "https://www.pixiv.net/i/153289809", "https://www.pixiv.net/member_illust.php?mode=medium&illust_id=153289809"))
            assertEquals("153289809", PixivAdapter.artworkId(u))
        assertNull(PixivAdapter.artworkId("https://example.com/artworks/1"))
    }

    @Test fun `pixiv cok sayfali eser`() = runBlocking {
        pages["/ajax/illust/153289809"] = """{"error":false,"body":{"illustTitle":"Yaz: Gecesi","userName":"Sanatçı","illustType":0,"pageCount":2,"urls":{"regular":"https://i.pximg.net/r.jpg"}}}"""
        pages["/ajax/illust/153289809/pages"] = """{"error":false,"body":[{"urls":{"small":"https://i.pximg.net/s0.jpg","original":"https://i.pximg.net/o0.png"},"width":2000,"height":3000},{"urls":{"small":"https://i.pximg.net/s1.jpg","original":"https://i.pximg.net/o1.png"},"width":2100,"height":3000}]}"""
        val m = PixivAdapter(f, base).analyze("https://www.pixiv.net/en/artworks/153289809")
        assertEquals(MediaKind.GALLERY, m.kind); assertEquals("Sanatçı/Yaz Gecesi (153289809)", m.folder)
        assertEquals(listOf(2000, 2100), m.images.map { it.width }); assertEquals("https://i.pximg.net/o1.png", m.images[1].url)
        assertEquals("https://www.pixiv.net/", m.images[0].headers["Referer"])
        assertEquals("https://www.pixiv.net/artworks/153289809", seen[0].getHeader("Referer"))
    }

    @Test fun `pixiv kisitli eser giris ister`() = runBlocking {
        pages["/ajax/illust/5"] = """{"error":false,"body":{"illustTitle":"x","userName":"y","illustType":0}}"""
        pages["/ajax/illust/5/pages"] = """{"error":false,"body":[{"urls":{"small":null,"original":null},"width":1,"height":1}]}"""
        val a = PixivAdapter(f, base)
        try { a.analyze("https://www.pixiv.net/artworks/5"); fail() } catch (e: NovaException) { assertEquals(ErrorKind.LOGIN_REQUIRED, e.kind) }
        try { a.analyze("https://www.pixiv.net/artworks/6"); fail() } catch (e: NovaException) { assertEquals(ErrorKind.FORBIDDEN, e.kind) }
    }

    @Test fun `reddit galerisi ve video ayrimi`() = runBlocking {
        fun post(d: String) = """[{"data":{"children":[{"data":$d}]}}]"""
        pages["/r/a/comments/1.json"] = post("""{"title":"T","author":"u","gallery_data":{"items":[{"media_id":"m1"},{"media_id":"m2"}]},"media_metadata":{"m1":{"s":{"u":"https://preview.redd.it/m1.jpg?s=1","x":10,"y":20}},"m2":{"s":{"u":"https://preview.redd.it/m2.png?s=1","x":10,"y":20}}}}""")
        pages["/r/a/comments/2.json"] = post("""{"title":"V","author":"u","url_overridden_by_dest":"https://v.redd.it/x"}""")
        val a = RedditAdapter(f, base)
        assertEquals(listOf("https://i.redd.it/m1.jpg", "https://i.redd.it/m2.png"), a.analyze("https://www.reddit.com/r/a/comments/1/t/")!!.images.map { it.url })
        assertNull(a.analyze("https://www.reddit.com/r/a/comments/2/t/"))
    }

    private fun deviant(id: Int, art: String, extended: String = "{}", signedIn: Boolean = false) {
        val media = """{"baseUri":"https://w/f/a.jpg","prettyName":"guzel","token":["T0","T1"],"types":[{"t":"150","r":0,"c":"/k/<prettyName>-150.jpg","w":150,"h":100},{"t":"350T","r":0,"c":"/k/<prettyName>-350.jpg","w":600,"h":400},{"t":"fullview","r":1,"c":"/k/<prettyName>-full.jpg","w":1200,"h":800}]}"""
        val state = """{"@@entities":{"user":{"7":{"username":"Çizer"}},"deviation":{"$id":{"title":"Dağ's","author":7,"media":$media,$art}},"deviationExtended":{"$id":$extended}},"@@publicSession":{"isLoggedIn":$signedIn}}"""
        val js = state.replace("\\", "\\\\").replace("\"", "\\\"").replace("'", "\\'")
        pages["/cizer/art/Dag-$id"] = "<html><script>window.__INITIAL_STATE__ = JSON.parse(\"$js\");window.x=1</script></html>"
    }

    @Test fun `deviantart oturumsuz sayfadaki en buyuk gorsel`() = runBlocking {
        deviant(1, """"type":"image","isDownloadable":true,"blockReasons":[]""", """{"additionalMedia":[{"media":{"baseUri":"https://w/f/b.jpg","types":[{"t":"fullview","w":900,"h":900}]}}]}""")
        val m = DeviantArtAdapter(f, base, base).analyze("https://www.deviantart.com/cizer/art/Dag-1")!!
        assertEquals(listOf("https://w/f/a.jpg/k/guzel-full.jpg?token=T1", "https://w/f/b.jpg"), m.images.map { it.url })
        assertEquals("https://w/f/a.jpg/k/guzel-350.jpg?token=T0", m.images[0].thumbUrl); assertEquals("Dağ's", m.title); assertEquals("Çizer", m.author)
    }

    @Test fun `deviantart ozgun dosyasi yalnizca oturumla ve calisiyorsa`() = runBlocking {
        fun ext(file: String) = """{"download":{"url":"$base/download/$file","width":8000,"height":5000}}"""
        pages["/download/a.png"] = "{}"
        deviant(2, """"type":"image","blockReasons":[]""", ext("a.png"), true)
        deviant(5, """"type":"image","blockReasons":[]""", ext("a.png"), false)
        deviant(6, """"type":"image","blockReasons":[]""", ext("yok.png"), true)
        val a = DeviantArtAdapter(f, base, base)
        assertEquals(listOf(8000, 1200, 1200), listOf(2, 5, 6).map { a.analyze("https://www.deviantart.com/cizer/art/Dag-$it")!!.images.single().width })
    }

    @Test fun `deviantart kisitli eser giris ister`() = runBlocking {
        deviant(3, """"type":"image","isMature":true,"isBlocked":true,"blockReasons":["mature_loggedout"]""")
        deviant(4, """"type":"image","isMature":true,"isBlocked":true,"blockReasons":["mature_filter"]""", signedIn = true)
        val a = DeviantArtAdapter(f, base, base)
        for ((id, word) in listOf(3 to "Giriş yapıp", 4 to "ayarlarından"))
            try { a.analyze("https://www.deviantart.com/cizer/art/Dag-$id"); fail() } catch (e: NovaException) { assertEquals(ErrorKind.LOGIN_REQUIRED, e.kind); assertTrue(e.message!!, word in e.message!!) }
    }

    @Test fun `diger gorsel siteleri`() = runBlocking {
        pages["/oembed"] = """{"type":"photo","title":"D","author_name":"a","url":"https://w/x.jpg","width":"800","height":"600"}"""
        pages["/projects/Ab1.json"] = """{"title":"A","user":{"full_name":"N"},"assets":[{"asset_type":"image","image_url":"https://c/1.jpg","width":5,"height":6},{"asset_type":"video"}]}"""
        pages["/services/oembed/"] = """{"type":"photo","title":"F","author_name":"a","url":"https://live.staticflickr.com/1_b.jpg","width":1024,"height":768}"""
        pages["/api/read/json"] = """var tumblr_api_read = {"posts":[{"slug":"bir-iki","photos":[{"photo-url-1280":"https://t/1.jpg","width":9,"height":8}],"photo-caption":""}]};"""
        assertEquals(800, DeviantArtAdapter(f, base, base).analyze("https://www.deviantart.com/a/art/x-1")!!.images[0].width)
        assertEquals(1, ArtStationAdapter(f, base).analyze("https://www.artstation.com/artwork/Ab1")!!.images.size)
        assertEquals("F", FlickrAdapter(f, base).analyze("https://www.flickr.com/photos/a/1")!!.title)
        val t = TumblrAdapter(f, base).analyze("https://www.tumblr.com/staff/123456789/bir-iki")!!
        assertEquals("bir iki", t.title); assertEquals("staff", t.author)
    }

    @Test fun `yt-dlp kaliteleri yalnizca var olanlar`() {
        val m = YtInfo.parse("""{"title":"V","uploader":"K","duration":100,"extractor_key":"Youtube","formats":[
            {"ext":"mhtml","format_note":"storyboard","vcodec":"none","acodec":"none","height":90},
            {"ext":"m4a","vcodec":"none","acodec":"mp4a","filesize":1000},
            {"ext":"mp4","vcodec":"avc1.6","acodec":"none","height":1080,"width":1920,"fps":30,"filesize":50000},
            {"ext":"webm","vcodec":"vp9","acodec":"none","height":1080,"width":1920,"fps":30,"filesize":40000},
            {"ext":"webm","vcodec":"none","acodec":"opus","filesize":900},
            {"ext":"mp4","vcodec":"avc1","acodec":"mp4a","height":360,"width":640,"fps":null,"filesize_approx":9000,"url":"https://p"}],
            "subtitles":{"tr":[{}],"live_chat":[{}]},"automatic_captions":{"en":[{}],"fr":[{}]}}""".replace("\n", ""), "https://youtu.be/x", "YouTube")
        val v = m.videos.single()
        assertEquals(listOf("1080p", "360p"), v.qualities.map { it.label })
        assertEquals(51000L, v.qualities[0].sizeBytes); assertEquals("H.264", v.qualities[0].codec); assertFalse(v.qualities[0].sizeIsEstimate)
        assertEquals(listOf("tr" to false, "en" to true), v.subtitles.map { it.lang to it.automatic }); assertTrue(v.hasWebm); assertEquals("https://p", v.previewUrl)
    }

    @Test fun `gosterilen boyut inecek dosyanindir`() {
        val v = YtInfo.parse("""{"title":"V","duration":100,"formats":[
            {"format_id":"140","ext":"m4a","vcodec":"none","acodec":"mp4a","filesize":1000,"protocol":"https","url":"https://a"},
            {"format_id":"251","ext":"webm","vcodec":"none","acodec":"opus","filesize":9000,"protocol":"https"},
            {"format_id":"137","ext":"mp4","vcodec":"avc1.6","acodec":"none","height":1080,"width":1920,"fps":30,"filesize":50000,"protocol":"https"},
            {"format_id":"248","ext":"webm","vcodec":"vp9","acodec":"none","height":1080,"width":1920,"fps":30,"filesize":70000,"protocol":"https"},
            {"format_id":"616","ext":"mp4","vcodec":"vp09","acodec":"none","height":1080,"width":1920,"fps":30,"protocol":"m3u8_native"},
            {"format_id":"136","ext":"mp4","vcodec":"avc1.4","acodec":"none","height":720,"width":1280,"fps":30,"tbr":8,"protocol":"https","url":"https://v"}]}""".replace("\n", ""), "https://youtu.be/x", "YouTube").videos.single()
        v.qualities[0].let { assertEquals(51000L, it.sizeBytes); assertFalse(it.sizeIsEstimate); assertEquals(79000L, it.webmBytes); assertTrue(it.measure.isEmpty()); assertTrue(it.selector!!, it.selector!!.startsWith("bv*[format_id='137']+ba[format_id='140']/bv*[height=1080]")) }
        v.qualities[1].let { assertEquals(101000L, it.sizeBytes); assertTrue(it.sizeIsEstimate); assertEquals(listOf("https://v", "https://a"), it.measure) }
    }

    @Test fun `yt-dlp dikey video ve coklu oge`() {
        val e = """{"title":"a","formats":[{"ext":"mp4","vcodec":"h264","height":1920,"width":1080}]}"""
        val m = YtInfo.parse("""{"_type":"playlist","title":"P","entries":[$e,$e]}""", "https://x.com/a", "X")
        assertEquals(listOf(1, 2), m.videos.map { it.playlistItem }); assertEquals("1080p", m.videos[0].qualities[0].label); assertTrue("height=1920" in m.videos[0].qualities[0].selector!!)
    }

    @Test fun `internet archive kaliteleri ve bolumler`() = runBlocking {
        fun f(n: String, h: Int, size: Long, len: String, orig: String? = null) = """{"name":"$n","height":"$h","width":"${h * 16 / 9}","size":"$size","length":"$len","format":"h.264"${orig?.let { ",\"original\":\"$it\"" }.orEmpty()}}"""
        pages["/metadata/Film"] = """{"metadata":{"title":"Film","creator":"Y"},"files":[${listOf(f("F_1080p.mkv", 1080, 9000, "5752.8"), f("F_PS3.mp4", 1080, 2000, "5752.81"), f("F_1080p.mp4", 480, 600, "95:52", "F_1080p.mkv"), f("F_1080p.ogv", 304, 400, "5752", "F_1080p.mkv")).joinToString()}]}"""
        pages["/metadata/Dizi"] = """{"metadata":{"title":"Dizi"},"files":[${f("Bölüm 1.mp4", 480, 5, "1500")},${f("Bölüm 2.mp4", 480, 5, "1500")}]}"""
        pages["/metadata/Yok"] = "{}"; pages["/metadata/Odunc"] = """{"metadata":{"title":"x","access-restricted-item":"true"},"files":[]}"""
        val a = ArchiveAdapter(f, base)
        val m = a.analyze("https://archive.org/details/Film?start=1")!!
        assertEquals(MediaKind.MOVIE, m.kind); assertEquals(listOf("1080p", "480p"), m.videos.single().qualities.map { it.label }); assertEquals("$base/download/Film/F_PS3.mp4", m.videos[0].qualities[0].directUrl)
        assertEquals(2, a.analyze("https://archive.org/details/Dizi")!!.videos.size)
        for ((id, k) in listOf("Yok" to ErrorKind.NOT_FOUND, "Odunc" to ErrorKind.FORBIDDEN)) try { a.analyze("https://archive.org/details/$id"); fail() } catch (e: NovaException) { assertEquals(k, e.kind) }
    }

    private fun embed(media: String) = "<script>s.handle({\"require\":[[\"X\",\"init\",[],[{\"contextJSON\":" + org.json.JSONObject.quote("""{"gql_data":{"shortcode_media":$media}}""") + "}]]]})</script>"
    private fun fallback(block: () -> MediaAnalysis?) = object : PlatformAdapter {
        override val id = "y"; override val displayName = "y"; override val section = Section.VIDEO
        override fun matches(url: String) = true
        override suspend fun analyze(url: String) = block()
    }

    private fun insta(section: Section, fb: PlatformAdapter? = null, sniffer: com.nova.downloader.analyzer.PageSniffer? = null) = InstagramAdapter(InstagramReader(f, sniffer, base), section, fb)
    private fun shown(opened: MutableList<String>, html: (String) -> String?) = object : com.nova.downloader.analyzer.PageSniffer {
        override suspend fun sniff(url: String) = null
        override suspend fun html(url: String, ready: (String) -> Boolean): String? { opened += url.removePrefix(base); return html(url)?.takeIf(ready) }
    }

    @Test fun `instagram bos kabuk yollarsa sayfa tarayicida okunur`() = runBlocking {
        pages["/p/F/embed/captioned/"] = "<html><title>Instagram</title><script>kabuk</script></html>"
        val opened = mutableListOf<String>()
        val m = insta(Section.VIDEO, fallback { fail("yt-dlp gerekmemeli"); null }, shown(opened) { """<img class="EmbeddedMediaImage" src="https://c/b.jpg"><span class="UsernameText">biri</span>""" }).analyze("https://www.instagram.com/p/F/?img_index=1")!!
        assertEquals("https://c/b.jpg", m.images.single().url); assertEquals(MediaKind.IMAGE, m.kind); assertEquals(listOf("/p/F/embed/captioned/"), opened)
    }

    @Test fun `gomme istegi uygulama adiyla ve oturumsuz gider`() = runBlocking {
        pages["/p/F/embed/captioned/"] = """<div data-media-type="GraphImage"><img class="EmbeddedMediaImage" src="https://c/b.jpg"></div>"""
        insta(Section.IMAGE).analyze("https://www.instagram.com/p/F/")
        assertEquals("Zembil", seen.single().getHeader("User-Agent")); assertEquals("", seen.single().getHeader("Cookie").orEmpty())
    }

    @Test fun `coklu gonderinin yalniz ilk fotografi tamam sayilmaz`() = runBlocking {
        pages["/p/S/embed/captioned/"] = """<div data-media-type="GraphSidecar"><img class="EmbeddedMediaImage" src="https://c/1.jpg"></div>"""
        try { insta(Section.IMAGE).analyze("https://www.instagram.com/p/S/"); fail() } catch (e: NovaException) { assertEquals(ErrorKind.BLOCKED, e.kind) }
    }

    @Test fun `gommeye kapali gonderi kendi sayfasindan okunur`() = runBlocking {
        fun pic(n: String) = """"image_versions2":{"candidates":[{"url":"https://c/$n-s.jpg?stp=dst-jpg_e35_s480x480_tt6"},{"url":"https://c/$n.jpg?stp=dst-jpg_e35_tt6"}]},"original_width":1080,"original_height":1350"""
        val page = """<script type="application/json">{"require":[[{"baska":{"code":"X",${pic("x")}}},{"data":{"code":"G","user":{"username":"biri"},"caption":{"text":"Tatil"},${pic("kapak")},"carousel_media":[{${pic("1")}},{"code":null,${pic("2")}},{${pic("k")},"video_versions":[{"type":101,"url":"https://c/v.mp4"}]}]}}]]}</script>"""
        val opened = mutableListOf<String>()
        val m = insta(Section.IMAGE, null, shown(opened) { if ("embed" in it) "<html></html>" else page }).analyze("https://www.instagram.com/biri/p/G/")!!
        assertEquals(listOf("https://c/1.jpg?stp=dst-jpg_e35_tt6", "https://c/2.jpg?stp=dst-jpg_e35_tt6"), m.images.map { it.url }); assertEquals(1080, m.images[0].width)
        assertEquals("https://c/v.mp4", m.videos.single().url); assertEquals("Tatil", m.title); assertEquals("biri", m.author)
        assertEquals(listOf("/p/G/embed/captioned/", "/p/G/"), opened)
    }

    @Test fun `bulunamayan gonderi ikinci adaptorde yeniden acilmaz`() = runBlocking {
        val opened = mutableListOf<String>(); val reader = InstagramReader(f, shown(opened) { null }, base)
        for (s in listOf(Section.VIDEO, Section.IMAGE)) try { InstagramAdapter(reader, s).analyze("https://www.instagram.com/p/Y/"); fail() } catch (e: NovaException) { assertEquals(ErrorKind.BLOCKED, e.kind) }
        assertEquals(2, opened.size)
        try { InstagramAdapter(reader, Section.VIDEO).analyze("https://www.instagram.com/p/Y/"); fail() } catch (e: NovaException) { }
        assertEquals(4, opened.size)
    }

    @Test fun `adresi verilmeyen video gizli sayfa acmadan bulunur`() = runBlocking {
        pages["/p/H/embed/captioned/"] = embed("""{"is_video":true,"display_url":"https://c/k.jpg"}""")
        val opened = mutableListOf<String>(); val ok = MediaAnalysis("u", MediaKind.VIDEO, "t", "Instagram")
        assertSame(ok, insta(Section.VIDEO, fallback { ok }, shown(opened) { null }).analyze("https://www.instagram.com/p/H/"))
        assertTrue(opened.isEmpty())
        val a = insta(Section.VIDEO, fallback { ok }); seen.clear()
        val e = a.preview("https://www.instagram.com/p/H/")!!; a.analyze("https://www.instagram.com/p/H/")
        assertEquals("https://c/k.jpg", e.thumbnail); assertTrue(e.videos[0].qualities.all { it.upTo }); assertEquals(1, seen.size)
        // yt-dlp veremezse gönderinin kendi sayfası yine denenir.
        try { insta(Section.VIDEO, fallback { throw NovaException(ErrorKind.LOGIN_REQUIRED) }, shown(opened) { null }).analyze("https://www.instagram.com/p/H/"); fail() } catch (e: NovaException) { assertEquals(ErrorKind.BLOCKED, e.kind) }
        assertEquals(listOf("/p/H/"), opened)
    }

    @Test fun `instagram herkese acik video girissiz`() = runBlocking {
        pages["/p/Ab-1/embed/captioned/"] = embed("""{"is_video":true,"video_url":"https://c/v.mp4?a=1&b=2","display_url":"https://c/k.jpg","dimensions":{"width":1080,"height":1920},"owner":{"username":"biri"},"edge_media_to_caption":{"edges":[{"node":{"text":"Güzel gün\nikinci"}}]}}""")
        val a = insta(Section.VIDEO, fallback { fail("yt-dlp gerekmemeli"); null })
        for (u in listOf("https://www.instagram.com/reel/Ab-1/?igsh=x", "https://www.instagram.com/biri/reel/Ab-1/", "https://www.instagram.com/p/Ab-1/")) {
            val m = a.analyze(u)!!
            assertEquals(MediaKind.VIDEO, m.kind); assertEquals("Güzel gün", m.title); assertEquals("biri", m.author)
            assertEquals("https://c/v.mp4?a=1&b=2", m.videos.single().qualities[0].directUrl); assertEquals(1080, m.videos[0].qualities[0].height); assertTrue(m.images.isEmpty())
        }
        assertEquals("https://www.instagram.com/p/Ab-1/embed/captioned/", a.browserUrl("https://www.instagram.com/reel/Ab-1/"))
    }

    @Test fun `instagram karisik gonderi ve tek fotograf`() = runBlocking {
        pages["/p/C/embed/captioned/"] = embed("""{"edge_sidecar_to_children":{"edges":[{"node":{"is_video":false,"display_url":"https://c/1.jpg","display_resources":[{"src":"https://c/1b.jpg","config_width":1080},{"src":"https://c/1s.jpg","config_width":640},{"src":"https://c/1k.jpg","config_width":150}]}},{"node":{"is_video":true,"video_url":"https://c/2.mp4"}}]}}""")
        pages["/p/F/embed/captioned/"] = """<div data-media-type="GraphImage"><img class="EmbeddedMediaImage" src="https://c/s.jpg" srcset="https://c/s.jpg 640w, https://c/b.jpg 1080w"></div><span class="UsernameText">biri</span>"""
        val m = insta(Section.VIDEO, null).analyze("https://www.instagram.com/p/C/")!!
        assertEquals(listOf("https://c/1b.jpg"), m.images.map { it.url }); assertEquals("https://c/1s.jpg", m.images[0].thumbUrl); assertEquals(1, m.videos.size); assertEquals(MediaKind.VIDEO, m.kind)
        assertEquals(MediaKind.IMAGE, insta(Section.IMAGE, null).analyze("https://www.instagram.com/p/C/")!!.kind)
        assertEquals("https://c/b.jpg", insta(Section.VIDEO, null).analyze("https://www.instagram.com/p/F/")!!.images.single().url)
    }

    @Test fun `karisik gonderide video adresi eksikse fotograflar kaybolmaz`() = runBlocking {
        pages["/p/X/embed/captioned/"] = embed("""{"edge_sidecar_to_children":{"edges":[{"node":{"is_video":false,"display_url":"https://c/1.jpg"}},{"node":{"is_video":true,"display_url":"https://c/kapak.jpg"}}]}}""")
        val clip = MediaAnalysis("https://www.instagram.com/p/X/", MediaKind.VIDEO, "t", "Instagram", videos = listOf(VideoSource("a", "https://c/2.mp4", "a", Transport.HTTP, emptyList())))
        val m = insta(Section.VIDEO, fallback { clip }).analyze("https://www.instagram.com/p/X/")!!
        assertEquals(listOf("https://c/1.jpg"), m.images.map { it.url }); assertEquals(clip.videos, m.videos)
    }

    @Test fun `instagram vermezse kapak gorseli video sayilmaz`() = runBlocking {
        pages["/p/K/embed/captioned/"] = """<div data-media-type="GraphVideo"><img class="EmbeddedMediaImage" src="https://c/kapak.jpg"></div>"""
        val a = insta(Section.VIDEO, fallback { throw NovaException(ErrorKind.LOGIN_REQUIRED) })
        for (u in listOf("https://www.instagram.com/p/K/", "https://www.instagram.com/reel/yok/"))
            try { a.analyze(u); fail() } catch (e: NovaException) { assertEquals(ErrorKind.BLOCKED, e.kind) }
        val ok = MediaAnalysis("u", MediaKind.VIDEO, "t", "Instagram")
        assertSame(ok, insta(Section.VIDEO, fallback { ok }).analyze("https://www.instagram.com/reel/yok/"))
    }

    @Test fun `youtube gonderisi`() = runBlocking {
        fun thumbs(n: String) = """{"image":{"thumbnails":[{"url":"https://yt3.ggpht.com/$n=s288-c-fcrop64=1,00000000ffffffff-rw-nd-v1","width":288,"height":288},{"url":"https://yt3.ggpht.com/$n=s640-c-fcrop64=1,00000000ffffffff-rw-nd-v1","width":640,"height":640},{"url":"https://yt3.ggpht.com/$n=s1000-c-fcrop64=1,00000000ffffffff-rw-nd-v1","width":1000,"height":1000}]}}"""
        fun post(id: String, extra: String) = """{"backstagePostRenderer":{"postId":"$id","authorText":{"runs":[{"text":"Kanal"}]},"contentText":{"runs":[{"text":"Yeni "},{"text":"video\nikinci satır"}]}$extra}}"""
        fun page(id: String, json: String) { pages["/post/$id"] = "<script>var ytInitialData = {\"contents\":[$json]};</script>" }
        val (a, b, c, d) = listOf("UgkxAAAAAAAAAA", "UgkxBBBBBBBBBB", "UgkxCCCCCCCCCC", "UgkxDDDDDDDDDD")
        page(a, post("UgkxBASKA00000", "") + "," + post(a, ""","backstageAttachment":{"postMultiImageRenderer":{"images":[{"backstageImageRenderer":${thumbs("x")}},{"backstageImageRenderer":${thumbs("y")}}]}}"""))
        page(b, post(b, ""","backstageAttachment":{"videoRenderer":{"videoId":"v1"}}""")); page(c, post(c, ""))
        page(d, """{"sharedPostRenderer":{"postId":"$d","originalPost":${post("UgkxASIL000000", ""","backstageAttachment":{"backstageImageRenderer":${thumbs("z")}}""")}}}""")
        var asked: String? = null; val clip = MediaAnalysis("u", MediaKind.VIDEO, "t", "YouTube")
        val site = YoutubePostAdapter(f, object : PlatformAdapter { override val id = "v"; override val displayName = "v"; override val section = Section.VIDEO; override fun matches(url: String) = true; override suspend fun analyze(url: String) = clip.also { asked = url } }, base)
        val m = site.analyze("https://youtube.com/post/$a?si=x")!!
        assertEquals(listOf("https://yt3.ggpht.com/x=s0", "https://yt3.ggpht.com/y=s0"), m.images.map { it.url }); assertTrue("=s640" in m.images[0].thumbUrl)
        assertEquals(MediaKind.GALLERY, m.kind); assertEquals("Yeni video", m.title); assertEquals("Kanal", m.author); assertEquals("SOCS=CAI", seen[0].getHeader("Cookie"))
        assertSame(clip, site.analyze("https://www.youtube.com/@kanal/community?lb=$b")); assertEquals("https://www.youtube.com/watch?v=v1", asked)
        assertEquals("https://yt3.ggpht.com/z=s0", site.analyze("https://m.youtube.com/post/$d")!!.images.single().url)
        try { site.analyze("https://www.youtube.com/post/$c"); fail() } catch (e: NovaException) { assertEquals(ErrorKind.NO_MEDIA, e.kind) }
        assertFalse(site.matches("https://www.youtube.com/watch?v=abc")); assertFalse(site.matches("https://example.com/post/$a"))
    }

    @Test fun `drm ve bos yanit`() {
        for ((json, kind) in listOf("""{"title":"a","formats":[{"has_drm":true,"vcodec":"avc1","height":1}]}""" to ErrorKind.DRM, """{"title":"a","formats":[]}""" to ErrorKind.UNSUPPORTED, "" to ErrorKind.UNSUPPORTED))
            try { YtInfo.parse(json, "https://a.com", null); fail() } catch (e: NovaException) { assertEquals(kind, e.kind) }
    }
}
