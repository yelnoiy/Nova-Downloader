package com.nova.downloader.analyzer

import android.content.Context
import com.nova.downloader.core.ErrorKind
import com.nova.downloader.core.Errors
import com.nova.downloader.core.ImageItem
import com.nova.downloader.core.NovaException
import com.nova.downloader.core.Section
import com.nova.downloader.core.Urls
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/** Son taranan sayfanın sonucu. [error] null ise [added] yeni görsel eklenmiştir. */
data class Collected(val url: String, val added: Int, val error: String? = null)

/** [bubble]: baloncuk şu an diğer uygulamaların üzerinde duruyor. [round]: liste her boşaltıldığında artar. */
data class BasketState(val on: Boolean = false, val bubble: Boolean = false, val items: List<ImageItem> = emptyList(), val busy: Int = 0, val last: Collected? = null, val round: Int = 0)

/** Gezerken bulunan görselleri indirmeden biriktirir. Liste uygulama kapansa da kaybolmaz. */
@Singleton
class ImageBasket @Inject constructor(private val analyzer: UniversalAnalyzer, private val sniffer: PageSniffer, private val probe: ImageProbe, @ApplicationContext context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val file = File(context.filesDir, "toplanan.json")
    private val write = Mutex()
    private val queue = Mutex()
    private val _state = MutableStateFlow(BasketState())
    val state: StateFlow<BasketState> = _state
    /** Baloncuğa dokununca aynı bağlantı ikinci kez taranmasın diye tutulur. */
    @Volatile var lastLink: String? = null
        private set
    private val loaded: Job = scope.launch(Dispatchers.IO) {
        val old = runCatching { fromJson(file.readText()) }.getOrDefault(emptyList())
        _state.update { it.copy(items = merge(old, it.items)) }
    }

    fun turn(on: Boolean) = _state.update { it.copy(on = on) }
    fun bubble(shown: Boolean) = _state.update { it.copy(bubble = shown) }

    fun clear() { lastLink = null; scope.launch { loaded.join(); _state.update { it.copy(items = emptyList(), last = null, round = it.round + 1) }; save() } }
    /** İndirilenler listeden düşer, kalanlar durur. */
    suspend fun remove(urls: Set<String>) { loaded.join(); _state.update { s -> s.copy(items = s.items.filter { it.url !in urls }) }; save() }

    /** Yeni eklenen görsel sayısını döndürür. */
    suspend fun add(page: String, title: String, images: List<ImageItem>): Int {
        if (images.isEmpty()) return 0
        loaded.join()
        val named = images.map { it.copy(pageUrl = page, title = title.ifBlank { Urls.host(page) }) }
        var added = 0
        _state.update { s -> val all = merge(s.items, named); added = all.size - s.items.size; if (added == 0) s else s.copy(items = all) }
        if (added > 0) save()
        return added
    }

    /** Bağlantıdaki sayfanın görsellerini arkada bulup listeye ekler. */
    fun collect(url: String): Job {
        lastLink = url
        _state.update { it.copy(busy = it.busy + 1) }
        return scope.launch {
            var result = Collected(url, 0, Errors.userMessage(NovaException(ErrorKind.UNKNOWN)))
            try {
                queue.withLock { find(url).let { (title, images) -> result = Collected(url, add(url, title, images)) } }
            } catch (e: CancellationException) { throw e } catch (e: Exception) {
                result = Collected(url, 0, Errors.userMessage(Errors.from(e)))
            } finally { _state.update { it.copy(busy = it.busy - 1, last = result) } }
        }
    }

    private suspend fun find(url: String): Pair<String, List<ImageItem>> {
        val special = analyzer.platforms.any { it.matches(url) }
        var failure: Exception? = null
        val quick = try { analyzer.analyze(url, Section.IMAGE) } catch (e: NovaException) { if (special || e.kind != ErrorKind.UNSUPPORTED && e.kind != ErrorKind.BLOCKED) throw e; failure = e; null }
        if (quick != null && (special || quick.images.size >= FEW || quick.file != null)) return quick.title to sized(quick.images)
        // Görsellerini betikle yükleyen sayfalarda HTML neredeyse boştur; sayfa arkada açılıp yeniden bakılır.
        val html = sniffer.html(url) { HtmlParser.parse(it, url).images.size >= FEW }?.let { HtmlParser.parse(it, url) }
        val best = listOfNotNull(quick?.let { it.title to it.images }, html?.let { it.title to it.images }).maxByOrNull { it.second.size } ?: throw failure ?: NovaException(ErrorKind.UNSUPPORTED)
        return best.first to sized(best.second)
    }

    /** Simge ve düğme gibi küçük resimler listeyi doldurmasın diye boyutlara bakılır. */
    private suspend fun sized(images: List<ImageItem>): List<ImageItem> = coroutineScope {
        val gate = Semaphore(4)
        images.take(PER_PAGE).map { async { gate.withPermit { probe.probe(it) } } }.awaitAll().filter { (it.width ?: 999) >= SMALL && (it.height ?: 999) >= SMALL }
    }

    private suspend fun save() = write.withLock {
        kotlinx.coroutines.withContext(Dispatchers.IO) { runCatching { val t = File(file.path + ".yeni"); t.writeText(toJson(_state.value.items)); if (!t.renameTo(file)) { file.delete(); t.renameTo(file) } } }
    }

    companion object {
        const val SMALL = 200
        const val LIMIT = 2000
        private const val FEW = 3
        private const val PER_PAGE = 300

        internal fun merge(a: List<ImageItem>, b: List<ImageItem>): List<ImageItem> = (a + b).distinctBy { it.url }.take(LIMIT)

        internal fun toJson(items: List<ImageItem>): String = JSONArray(items.map { i ->
            JSONObject().put("u", i.url).put("k", i.thumbUrl).put("g", i.width).put("y", i.height).put("b", i.sizeBytes).put("s", i.pageUrl).put("a", i.title).put("h", JSONObject(i.headers))
        }).toString()

        internal fun fromJson(text: String): List<ImageItem> = JSONArray(text).let { a -> List(a.length()) { n ->
            val o = a.getJSONObject(n); val h = o.getJSONObject("h")
            ImageItem(o.getString("u"), o.getString("k"), o.optInt("g").takeIf { it > 0 }, o.optInt("y").takeIf { it > 0 }, o.optLong("b").takeIf { it > 0 },
                h.keys().asSequence().associateWith { h.getString(it) }, pageUrl = o.optString("s").ifEmpty { null }, title = o.optString("a").ifEmpty { null })
        } }
    }
}
