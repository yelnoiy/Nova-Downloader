package com.nova.downloader.analyzer

import com.nova.downloader.core.ErrorKind
import com.nova.downloader.core.Errors
import com.nova.downloader.core.FileItem
import com.nova.downloader.core.FileTypes
import com.nova.downloader.core.ImageItem
import com.nova.downloader.core.MediaAnalysis
import com.nova.downloader.core.MediaKind
import com.nova.downloader.core.Names
import com.nova.downloader.core.NovaException
import com.nova.downloader.core.PlatformAdapter
import com.nova.downloader.core.Quality
import com.nova.downloader.core.Section
import com.nova.downloader.core.Transport
import com.nova.downloader.core.Urls
import com.nova.downloader.core.VideoSource
import com.nova.downloader.core.section
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Tek bağlantı analiz motoru. Sıra: siteye özel adaptörler, doğrudan dosya/yayın listesi,
 * sayfanın HTML'i, en son her siteyi deneyen genel adaptör (priority < 0).
 */
@Singleton
class UniversalAnalyzer @Inject constructor(private val fetcher: PageFetcher, adapters: Set<@JvmSuppressWildcards PlatformAdapter>) {
    private val probe = StreamProbe(fetcher)
    private val all = adapters.sortedByDescending { it.priority }
    val platforms: List<PlatformAdapter> get() = all.filter { it.priority >= 0 }

    /** [analyze] sürerken gösterilecek ad ve kapak. Yalnızca hız içindir; hatası sonucu etkilemez. */
    suspend fun preview(input: String): MediaAnalysis? {
        val url = Urls.normalize(input) ?: return null
        val site = platforms.firstOrNull { it.section == Section.VIDEO && it.matches(url) } ?: return null
        return try { site.preview(url)?.copy(pending = true) } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
    }

    suspend fun analyze(input: String, prefer: Section? = null): MediaAnalysis {
        val url = Urls.normalize(input) ?: throw NovaException(ErrorKind.INVALID_URL)
        var failure: NovaException? = null
        suspend fun attempt(block: suspend () -> MediaAnalysis?): MediaAnalysis? = try { block() } catch (e: java.io.IOException) {
            val err = Errors.from(e)
            if (err.kind == ErrorKind.DRM) throw err
            // Anlamlı ilk hatayı sakla; "medya yok" diğerlerini ezmesin.
            if (failure == null || failure!!.kind == ErrorKind.UNSUPPORTED || failure!!.kind == ErrorKind.UNKNOWN) failure = err
            null
        }
        val special = platforms.filter { it.matches(url) }.sortedByDescending { (if (it.section == prefer) 1000 else 0) + it.priority }
        special.firstOrNull { it.exclusive }?.let { return it.analyze(url) ?: throw NovaException(ErrorKind.UNSUPPORTED) }
        for (a in special) attempt { a.analyze(url) }?.let { return it }

        val generic = attempt { generic(url, prefer) }
        // Görsel sitesi giriş istediyse sayfadaki bulanık ön izleme veya başka eserler sonuç gibi gösterilmez.
        failure?.takeIf { it.kind == ErrorKind.LOGIN_REQUIRED && generic?.videos.isNullOrEmpty() && generic?.file == null && special.any { s -> s.section == Section.IMAGE } }?.let { throw it }
        // Sayfada yalnızca görsel bulunduysa ve kullanıcı görsel istemediyse gömülü video olabilir.
        if (generic != null && (generic.videos.isNotEmpty() || generic.file != null || prefer == Section.IMAGE || generic.kind == MediaKind.IMAGE)) return generic
        // Site gönderiyi vermediyse sayfadaki kapak görseli sonuç gibi gösterilmez.
        failure?.takeIf { it.kind == ErrorKind.BLOCKED }?.let { throw it }
        for (a in all.filter { it.priority < 0 && it.matches(url) && special.none { s -> s.section == Section.VIDEO } })
            attempt { a.analyze(url) }?.let { return it.copy(images = generic?.images.orEmpty(), loose = true) }
        return generic ?: throw failure ?: NovaException(ErrorKind.UNSUPPORTED)
    }


    /** Tarayıcının sayfada gördüğü adresleri kalite bilgisiyle bir araya getirir. */
    suspend fun detected(pageUrl: String, title: String, videos: List<SniffedMedia>, images: List<ImageItem>): MediaAnalysis = coroutineScope {
        var drm = false
        val errors = java.util.Collections.synchronizedList(ArrayList<NovaException>())
        val durations = java.util.Collections.synchronizedList(ArrayList<Long>())
        val children = java.util.Collections.synchronizedSet(HashSet<String>())
        val found = videos.distinctBy { it.url }.take(16).mapIndexed { i, v ->
            async {
                try {
                    val headers = v.headers.ifEmpty { mapOf("Referer" to pageUrl) }
                    val p = fetcher.open(v.url, headers)
                    val text = p.text
                    if (text != null) { children += Manifests.children(text, p.url); probe.read(p.url, text, headers).let { m -> m.durationSec?.let { durations += it }; streamSource("t$i", v.url, m, headers, null) } }
                    else VideoSource("t$i", v.url, Names.fromUrl(v.url), Transport.HTTP, listOf(sized(v.url, p.size, headers)), true, headers = headers, previewUrl = v.url)
                } catch (e: NovaException) { if (e.kind == ErrorKind.DRM) drm = true else errors += e; null }
            }
        }.awaitAll().filterNotNull()
        // Kaliteli ana listeler önde; reklam olabilecek küçük dosyalar sonda.
        val sources = found.filter { it.url !in children }.sortedWith(compareByDescending<VideoSource> { it.transport == Transport.YTDLP }.thenByDescending { it.qualities.size }.thenByDescending { it.qualities.firstOrNull()?.height ?: 0 }.thenByDescending { it.qualities.firstOrNull()?.sizeBytes ?: 0 })
        if (sources.isEmpty() && drm) throw NovaException(ErrorKind.DRM)
        // Yayın bulundu ama açılamadıysa "medya yok" yerine gerçek neden söylenir.
        if (sources.isEmpty() && images.isEmpty()) throw errors.firstOrNull { it.kind != ErrorKind.UNSUPPORTED } ?: NovaException(ErrorKind.UNSUPPORTED)
        MediaAnalysis(pageUrl, if (sources.isNotEmpty()) MediaKind.VIDEO else MediaKind.GALLERY, title.ifBlank { Urls.host(pageUrl) }, Urls.host(pageUrl), durationSec = durations.maxOrNull(), videos = sources, images = images, folder = Names.sanitize(title, Urls.host(pageUrl)))
    }

    /** Boyutu bilinmeyen ya da tahmini olan kaliteleri ölçer; her biri ölçüldükçe [done] çağrılır. */
    suspend fun sizes(m: MediaAnalysis, done: (source: Int, quality: Int, Quality) -> Unit) = coroutineScope {
        val gate = Semaphore(6)
        m.videos.flatMapIndexed { s, v -> v.qualities.mapIndexedNotNull { i, q -> if (q.measure.isEmpty() || v.live) null else Triple(s, i, q) } }.take(40).forEach { (s, i, q) ->
            launch {
                val headers = m.videos[s].let { it.headers + it.previewHeaders }
                val parts = gate.withPermit { q.measure.map { async { probe.length(it, headers) } }.awaitAll() }
                // Parçalardan biri ölçülemediyse eldeki tahmin kalır.
                done(s, i, if (parts.any { it == null }) q.copy(measure = emptyList()) else q.copy(sizeBytes = parts.sumOf { it!!.first }, sizeIsEstimate = parts.any { !it!!.second }, measure = emptyList()))
            }
        }
    }

    private suspend fun generic(url: String, prefer: Section?): MediaAnalysis? {
        val page = fetcher.open(url)
        val ext = FileTypes.extForMime(page.mime) ?: FileTypes.extOf(page.url)
        val text = page.text
        if (text != null && (ext in FileTypes.manifest || text.startsWith("#EXTM3U") || text.take(500).contains("<MPD")))
            return manifestAnalysis(page.url, text)
        if (text != null && (page.mime.isEmpty() || "html" in page.mime)) return fromHtml(page.url, text, prefer)
        return direct(page, ext)
    }

    /** Doğrudan dosyanın çözünürlüğü, başlığı başta duruyorsa ilk baytlardan okunur. */
    private suspend fun sized(url: String, size: Long?, headers: Map<String, String>): Quality {
        val frame = try { FrameSize.of(fetcher.bytes(url, 256 * 1024, headers)) } catch (e: NovaException) { null }
        return Quality(frame?.let { (w, h) -> minOf(w, h) } ?: StreamProbe.heightIn(url) ?: 0, frame?.let { (w, h) -> maxOf(w, h) }, sizeBytes = size, directUrl = url)
    }

    private suspend fun manifestAnalysis(url: String, text: String): MediaAnalysis {
        val title = Names.fromUrl(url).substringBeforeLast('.')
        val m = probe.read(url, text, emptyMap())
        return MediaAnalysis(url, MediaKind.VIDEO, title, Urls.host(url), durationSec = m.durationSec, videos = listOf(streamSource("yayin", url, m, emptyMap(), null)))
    }

    private fun direct(page: Page, ext: String): MediaAnalysis {
        val name = page.name ?: Names.fromUrl(page.url)
        val title = name.substringBeforeLast('.').ifEmpty { name }
        val host = Urls.host(page.url)
        return when (val kind = FileTypes.kindOf(ext)) {
            MediaKind.VIDEO, MediaKind.AUDIO -> MediaAnalysis(page.url, kind, title, host, videos = listOf(
                VideoSource("dosya", page.url, "Doğrudan dosya", Transport.HTTP, listOf(Quality(0, sizeBytes = page.size, directUrl = page.url)), hasAudioOnly = kind == MediaKind.VIDEO, previewUrl = page.url)))
            MediaKind.IMAGE -> MediaAnalysis(page.url, kind, title, host, thumbnail = page.url, images = listOf(ImageItem(page.url, sizeBytes = page.size, fileName = name)))
            else -> MediaAnalysis(page.url, MediaKind.FILE, title, host, file = FileItem(page.url, name, page.size, page.mime))
        }
    }

    private suspend fun fromHtml(url: String, html: String, prefer: Section?): MediaAnalysis? = coroutineScope {
        val page = HtmlParser.parse(html, url)
        // Film siteleri oynatıcıyı çoğunlukla ayrı bir çerçevede tutar.
        val frames = page.frames.take(4).map { f ->
            async { runCatching { fetcher.open(f, mapOf("Referer" to url)) }.onFailure { if (it is CancellationException) throw it }.getOrNull()?.text?.let { f to HtmlParser.parse(it, f) } }
        }.awaitAll().filterNotNull()
        var drm = false
        val streams = (page.manifests.map { it to url } + frames.flatMap { (f, m) -> m.manifests.map { it to f } }).distinctBy { it.first }.take(8).mapIndexed { i, (m, ref) ->
            async {
                val headers = mapOf("Referer" to ref)
                try { fetcher.open(m, headers).let { p -> probe.read(p.url, p.text ?: throw NovaException(ErrorKind.UNSUPPORTED), headers) }.let { r -> r.durationSec to streamSource("yayin$i", m, r, headers, page.thumbnail) } } catch (e: NovaException) { if (e.kind == ErrorKind.DRM) drm = true; null }
            }
        }.awaitAll().filterNotNull()
        val files = page.videos.map { it to url } + frames.flatMap { (f, m) -> m.videos.map { it to f } }
        val direct = files.distinctBy { it.first.url }.take(30).let { list ->
            val sized = list.map { (v, ref) -> async {
                val headers = mapOf("Referer" to ref)
                val info = try { fetcher.open(v.url, headers) } catch (e: NovaException) { null }
                if (info == null || info.text != null) null else Triple(v, headers, info.size)
            } }.awaitAll().filterNotNull()
            // Aynı oynatıcının farklı kaliteleri tek kaynakta toplanır.
            val (withHeight, others) = sized.partition { it.first.height != null }
            val grouped = withHeight.groupBy { Triple(it.first.poster, it.first.group, it.second) }.values.mapIndexed { i, g ->
                VideoSource("dosya-k$i", g[0].first.url, Names.fromUrl(g.maxBy { it.first.height ?: 0 }.first.url).substringBeforeLast('.'), Transport.HTTP, Manifests.best(g.map { (v, _, s) -> Quality(v.height!!, sizeBytes = s, directUrl = v.url) }), true, headers = g[0].second, previewUrl = g[0].first.url)
            }
            grouped + others.mapIndexed { i, (v, h, s) -> VideoSource("dosya$i", v.url, v.label ?: Names.fromUrl(v.url), Transport.HTTP, listOf(Quality(0, sizeBytes = s, directUrl = v.url)), true, headers = h, previewUrl = v.url) }
        }
        val videos = streams.map { it.second } + direct
        if (videos.isEmpty() && drm && prefer != Section.IMAGE) throw NovaException(ErrorKind.DRM)
        if (videos.isEmpty() && page.images.isEmpty()) return@coroutineScope null
        val kind = when {
            videos.isEmpty() || prefer == Section.IMAGE && page.images.isNotEmpty() -> MediaKind.GALLERY
            page.movie -> MediaKind.MOVIE
            else -> MediaKind.VIDEO
        }
        MediaAnalysis(url, kind, page.title, Urls.host(url), thumbnail = page.thumbnail, durationSec = streams.mapNotNull { it.first }.maxOrNull(), videos = videos, images = page.images,
            folder = page.title.takeIf { kind == MediaKind.MOVIE || kind == MediaKind.GALLERY }?.let { Names.sanitize(it) }, maybeVideo = videos.isEmpty() && page.player, loose = true)
    }

    private fun streamSource(id: String, url: String, m: Manifest, headers: Map<String, String>, thumb: String?) = VideoSource(
        id, url, listOfNotNull(m.qualities.firstOrNull()?.takeIf { it.height > 0 }?.label, if (".mpd" in url) "DASH yayını" else "HLS yayını").joinToString(" "), Transport.YTDLP,
        m.qualities.ifEmpty { listOf(Quality(0, selector = StreamProbe.ANY)) }, hasAudioOnly = true, headers = headers, previewUrl = url, live = m.live
    )
}

sealed interface AnalysisState {
    data object Idle : AnalysisState
    data class Loading(val url: String, /** Sayfa arkada açılmış, video bekleniyor. */ val opening: Boolean = false) : AnalysisState
    data class Ready(val media: MediaAnalysis) : AnalysisState
    data class Failed(val url: String, val error: NovaException, val loginUrl: String?, val openUrl: String = url) : AnalysisState
}

/** [headers]: sayfanın bu adresi isterken kullandığı Referer ve User-Agent. */
data class SniffedMedia(val url: String, val headers: Map<String, String> = emptyMap())
data class SniffedPage(val url: String, val title: String, val videos: List<SniffedMedia>)

/** Sayfayı görünmeden gerçek bir tarayıcıda açar ve yüklediği videoları izler. Bir şey bulamazsa null döner. */
interface PageSniffer {
    suspend fun sniff(url: String): SniffedPage?
    /** Sayfayı görünmeden açar; içeriği [ready] kabul edince HTML'ini verir, kabul etmezse null döner. */
    suspend fun html(url: String, ready: (String) -> Boolean): String? = null
}

/** Ana ekran, video ve görsel bölümlerinin paylaştığı analiz oturumu. */
@Singleton
class AnalysisSession @Inject constructor(private val analyzer: UniversalAnalyzer, private val sniffer: PageSniffer) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val states = Section.entries.associateWith { MutableStateFlow<AnalysisState>(AnalysisState.Idle) }
    private val _home = MutableStateFlow<AnalysisState>(AnalysisState.Idle)
    private val _route = MutableStateFlow<Section?>(null)
    private var job: Job? = null

    val home: StateFlow<AnalysisState> = _home
    /** Analiz bitince açılması gereken bölüm; arayüz açınca [routed] çağırır. */
    val route: StateFlow<Section?> = _route
    fun routed() { _route.value = null }
    val platforms get() = analyzer.platforms
    fun state(section: Section): StateFlow<AnalysisState> = states.getValue(section)

    /** [from] null ise ana ekrandan başlatılmıştır ve türe göre yönlendirilir. */
    fun submit(input: String, from: Section? = null) {
        stop()
        val origin = from?.let { states.getValue(it) } ?: _home
        origin.value = AnalysisState.Loading(input)
        job = scope.launch {
            val placed = AtomicBoolean()
            val early = if (from == Section.IMAGE) null else launch { analyzer.preview(input)?.let { ensureActive(); placed.set(true); show(it, origin, from) } }
            // Ön bilgi ekrandaysa sonuç aynı yerde güncellenir; kullanıcı bu arada başka ekrana geçtiyse geri çekilmez.
            suspend fun shown(): Boolean { early?.cancelAndJoin(); return placed.get() }
            try {
                val media = find(input, from) { if (origin.value is AnalysisState.Loading) origin.value = AnalysisState.Loading(input, true) }
                if (!shown()) show(media, origin, from)
                else if (media.videos.isNotEmpty()) states.getValue(Section.VIDEO).let { if (pending(it.value)) it.value = AnalysisState.Ready(media) }
                else { states.getValue(Section.VIDEO).value = AnalysisState.Idle; show(media, origin, Section.VIDEO) }
                measure(media)
            } catch (e: CancellationException) { throw e } catch (e: Exception) {
                val url = Urls.normalize(input) ?: input
                val login = analyzer.platforms.firstOrNull { it.matches(url) && it.loginUrl != null }?.loginUrl
                val target = if (shown()) states.getValue(Section.VIDEO) else origin
                target.value = AnalysisState.Failed(url, Errors.from(e), login, analyzer.platforms.firstOrNull { it.matches(url) }?.browserUrl(url) ?: url)
            }
        }
    }

    /** Sonuç ekrandayken eksik boyutlar arkada tamamlanır; liste bunu beklemez. */
    private suspend fun measure(media: MediaAnalysis) = analyzer.sizes(media) { s, i, q ->
        states.getValue(Section.VIDEO).update { now ->
            val m = (now as? AnalysisState.Ready)?.media?.takeIf { it.pageUrl == media.pageUrl && !it.pending && it.videos.getOrNull(s)?.id == media.videos[s].id } ?: return@update now
            AnalysisState.Ready(m.copy(videos = m.videos.mapIndexed { k, v -> if (k != s) v else v.copy(qualities = v.qualities.mapIndexed { n, old -> if (n == i) q else old }) }))
        }
    }

    private fun pending(s: AnalysisState) = (s as? AnalysisState.Ready)?.media?.pending == true

    private fun stop() {
        job?.cancel()
        states.values.forEach { if (it.value is AnalysisState.Loading || pending(it.value)) it.value = AnalysisState.Idle }
    }

    /** Önce hızlı yöntemler; video çıkmazsa sayfa arkada açılıp oynatıcının yüklediği adres aranır. */
    suspend fun find(input: String, from: Section? = null, opening: () -> Unit = {}): MediaAnalysis {
        var failure: NovaException? = null
        val quick = try { analyzer.analyze(input, from) } catch (e: NovaException) {
            if (from == Section.IMAGE || e.kind !in setOf(ErrorKind.UNSUPPORTED, ErrorKind.BLOCKED, ErrorKind.UNKNOWN)) throw e
            failure = e; null
        }
        val imagesOnly = quick != null && quick.videos.isEmpty() && quick.file == null
        if (quick != null && !(imagesOnly && quick.maybeVideo && from != Section.IMAGE)) return quick
        val url = Urls.normalize(input) ?: throw NovaException(ErrorKind.INVALID_URL)
        opening()
        val page = sniffer.sniff(analyzer.platforms.firstOrNull { it.matches(url) }?.browserUrl(url) ?: url)
        if (page != null && page.videos.isNotEmpty()) try {
            return analyzer.detected(page.url, page.title.ifBlank { quick?.title.orEmpty() }, page.videos, emptyList()).copy(pageUrl = url, thumbnail = quick?.thumbnail)
        } catch (e: NovaException) { if (e.kind == ErrorKind.DRM) throw e; if (e.kind != ErrorKind.UNSUPPORTED) failure = e }
        // Video bölümünden arandıysa sayfadaki görseller sonuç gibi gösterilmez.
        return quick?.takeIf { from == null } ?: throw failure ?: NovaException(ErrorKind.UNSUPPORTED)
    }

    /** Tarayıcının bulduğu medyayı gösterir. */
    fun present(pageUrl: String, title: String, videos: List<SniffedMedia>, images: List<ImageItem>) {
        stop()
        _home.value = AnalysisState.Loading(pageUrl)
        job = scope.launch {
            try { analyzer.detected(pageUrl, title, videos, images).let { show(it, _home, null); measure(it) } }
            catch (e: CancellationException) { throw e } catch (e: Exception) { _home.value = AnalysisState.Failed(pageUrl, Errors.from(e), null) }
        }
    }

    private suspend fun show(media: MediaAnalysis, origin: MutableStateFlow<AnalysisState>, from: Section?) {
        val target = when {
            from == Section.IMAGE && media.images.isNotEmpty() -> Section.IMAGE
            from == Section.VIDEO && media.videos.isNotEmpty() -> Section.VIDEO
            else -> media.kind.section
        }
        val ready = AnalysisState.Ready(media)
        if (target == Section.FILE) { origin.value = AnalysisState.Idle; _home.value = ready }
        else { origin.value = AnalysisState.Idle; states.getValue(target).value = ready }
        if (target != from) _route.value = target
    }

    /** Karışık içerikte fotoğraf ile video ekranı arasında geçer. */
    fun switchTo(to: Section) {
        val from = if (to == Section.IMAGE) Section.VIDEO else Section.IMAGE
        val media = (states.getValue(from).value as? AnalysisState.Ready)?.media ?: return
        states.getValue(to).value = AnalysisState.Ready(media.copy(kind = if (to == Section.IMAGE) MediaKind.GALLERY else MediaKind.VIDEO))
        states.getValue(from).value = AnalysisState.Idle
        _route.value = to
    }

    fun clear(section: Section?) { job?.cancel(); (section?.let { states.getValue(it) } ?: _home).value = AnalysisState.Idle }
}
