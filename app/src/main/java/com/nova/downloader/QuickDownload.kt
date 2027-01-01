package com.nova.downloader

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.addCallback
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.core.app.NotificationManagerCompat
import androidx.hilt.work.HiltWorker
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.nova.downloader.core.BulkQuality
import com.nova.downloader.core.Playlists
import com.nova.downloader.core.SettingsRepository
import com.nova.downloader.core.Urls
import com.nova.downloader.engine.Notices
import com.nova.downloader.ui.Clipboard
import com.nova.downloader.ui.NovaTheme
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import javax.inject.Inject

/** Bütün bir oynatma listesi sormadan indirilmez; seçim ekranı açılır. */
internal fun ComponentActivity.openPlaylist(urls: List<String>): Boolean {
    val list = urls.singleOrNull()?.takeIf { Playlists.only(it) != null } ?: return false
    startActivity(Intent(this, MainActivity::class.java).setAction(Intent.ACTION_SEND).putExtra(Intent.EXTRA_TEXT, list).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    finish(); return true
}

/** Ekranın altında kısaca görünecek söz. [problem]: kısa yazılar kapalı olsa da gösterilir, çünkü nedeni başka yerde yazmaz. */
data class Word(val text: String, val problem: Boolean = false)

/** Uygulamayı açmadan, ayardaki kaliteyle indirmeye başlayan görünmez pencereler. */
abstract class InstantActivity : ComponentActivity() {
    @Inject lateinit var bulk: BulkList
    @Inject lateinit var settings: SettingsRepository

    /** [again]: klasörde olsa da indirilir. */
    protected fun start(text: String?, missing: String, again: Boolean = false) {
        val urls = Urls.extractAll(text)
        if (openPlaylist(urls)) return
        lifecycleScope.launch {
            val s = settings.settings.first()
            if (s.pickPhotos && mayHavePhotos(urls) && ask(urls)) return@launch
            leave(if (urls.isEmpty()) Word(missing, true) else bulk.quickly(applicationContext, urls, s.quickQuality, again))
        }
    }

    /** true: indirilecekler ekranda seçtirilecek. */
    protected open fun ask(urls: List<String>) = false

    protected suspend fun leave(word: Word) {
        if (word.text.isNotEmpty() && (word.problem || settings.settings.first().popups)) Toast.makeText(applicationContext, word.text, Toast.LENGTH_LONG).show()
        finish()
    }
}

/**
 * Bağlantıları arka planda indirtir ve ekranda gösterilecek sözü döndürür. Klasörde zaten duran dosya inmez, bildirimle haber verilir;
 * bildirimler kapalıysa kullanıcı nedenini göremeyeceği için yine iner.
 */
internal suspend fun BulkList.quickly(c: Context, urls: List<String>, quality: BulkQuality, again: Boolean = false): Word {
    if (!quick(urls, quality, !again && NotificationManagerCompat.from(c).areNotificationsEnabled())) return Word("Zembil: toplu liste dolu, önce listeyi boşalt", true)
    QuickWorker.start(c)
    return Word("Zembil indiriyor: ${quality.label}")
}

/** Paylaş menüsündeki "Zembil ile hemen indir". */
@AndroidEntryPoint
class QuickDownloadActivity : InstantActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val text = intent.getStringExtra(Intent.EXTRA_TEXT); val again = intent.getBooleanExtra(Notices.EXTRA_AGAIN, false)
        if (again) text?.let { NotificationManagerCompat.from(this).cancel(Notices.twinId(it)) }
        start(text, "Paylaşılan metinde bağlantı yok.", again)
    }
}

/** Bildirim panelindeki düğme ve widget: kopyalanmış bağlantıyı indirir. Ayar açıksa birden çok fotoğrafı önce [PickWindow] ile seçtirir. */
@AndroidEntryPoint
class PasteActivity : InstantActivity() {
    private val picker: PickViewModel by viewModels()
    private var read = false
    private var drawn = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Ekran döndüğünde kaldığı yerden sürer; pano yeniden okunmaz. Bildirimden açıldıysa bağlantılar bellidir.
        if (picker.state.value != null) { read = true; follow() }
        else intent.getStringExtra(Notices.EXTRA_CHOOSE)?.let { read = true; picker.open(Urls.extractAll(it)); follow() }
    }

    override fun ask(urls: List<String>): Boolean { picker.open(urls); follow(); return true }

    private val choosing get() = picker.state.value?.media?.isNotEmpty() == true

    /** Tek fotoğraf ve video sormadan iner. Okuma uzarsa ekran donmuş sanılmasın diye küçük bir kutu çıkar; birden çok fotoğrafta yerini seçim alır. */
    private fun follow() {
        onBackPressedDispatcher.addCallback(this) { if (choosing) finish() else picker.later() }
        lifecycleScope.launch { delay(GRACE_MS); if (picker.state.value?.done == null) draw() }
        lifecycleScope.launch { picker.state.filterNotNull().collect { s -> if (s.done != null) leave(s.done) else if (s.media.isNotEmpty()) draw() } }
    }

    private fun draw() {
        if (drawn || isFinishing) return
        drawn = true
        SystemBarStyle.dark(Color.TRANSPARENT).let { enableEdgeToEdge(it, it) }
        setContent {
            val s by picker.settings.collectAsStateWithLifecycle()
            val state by picker.state.collectAsStateWithLifecycle()
            s?.let { NovaTheme(it.theme, it.glass, it.accent) { state?.takeIf { p -> p.done == null }?.let { p ->
                if (p.media.isNotEmpty()) PickWindow(p.media, ::finish, picker::send) else ReadingCard(picker::later, picker::all) { picker.cancel(); finish() }
            } } }
        }
    }

    // Başka uygulamaya geçilince pencere arkada, bir daha ulaşılamayacak biçimde kalmaz. Henüz sorulmamışsa okuma arkada sürer.
    override fun onUserLeaveHint() { super.onUserLeaveHint(); if (choosing) finish() else picker.later() }

    // Android panoyu yalnızca odaktaki pencereye verir; onCreate sırasında pano boş görünür.
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) go()
    }

    // Odak hiç gelmezse görünmez pencere ekranın üstünde kalıp dokunmaları yutmasın.
    override fun onResume() { super.onResume(); lifecycleScope.launch { delay(2500); go() } }

    private fun go() {
        if (read) return
        read = true
        start(Clipboard.text(this), "Panoda bağlantı yok. Önce indireceğin bağlantıyı kopyala.")
    }

    private companion object { const val GRACE_MS = 600L }
}

/** İndirilmesi istenen bağlantıları uygulama ekranda değilken de okuyup kuyruğa koyar. */
@HiltWorker
class QuickWorker @AssistedInject constructor(@Assisted context: Context, @Assisted params: WorkerParameters, private val bulk: BulkList, private val notices: Notices) : CoroutineWorker(context, params) {
    override suspend fun getForegroundInfo() = notices.reading()

    override suspend fun doWork(): Result {
        runCatching { setForeground(getForegroundInfo()) }
        // Okunamayan bağlantı Toplu link listesinde hatasıyla durur; oradan yeniden denenebilir.
        bulk.finish().forEach { notices.unread(it.url, it.error!!) }
        bulk.takeSkipped().forEach { notices.twin(it.url, it.name, it.count, it.left) }
        return Result.success()
    }

    companion object {
        fun start(c: Context) {
            WorkManager.getInstance(c).enqueueUniqueWork("nova-hemen", ExistingWorkPolicy.APPEND_OR_REPLACE, OneTimeWorkRequestBuilder<QuickWorker>().setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST).build())
        }
    }
}
