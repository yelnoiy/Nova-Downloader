package com.nova.downloader.settings

import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.content.FileProvider
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

data class UpdateInfo(val versionCode: Int, val versionName: String, val notes: String, val file: String, val size: Long, val sha256: String)

/** Derleme zamanında belirlenen adres ve sürüm. */
data class UpdateConfig(val baseUrl: String, val versionCode: Int, val versionName: String, val abis: List<String> = Build.SUPPORTED_ABIS.toList())

/**
 * GitHub'daki son sürümün surum.json dosyasına bakar, telefonun işlemcisine uygun APK'yı indirir ve doğrular.
 * Kurulumu her zaman Android'in kendi yükleyicisi onaylatır; imzası farklı APK'yı sistem kabul etmez.
 */
@Singleton
class Updater @Inject constructor(@ApplicationContext private val context: Context, private val config: UpdateConfig) {
    val enabled get() = config.baseUrl.isNotEmpty()
    private val client = OkHttpClient()
    private val dir = File(context.cacheDir, "guncelleme")

    suspend fun check(): UpdateInfo? = withContext(Dispatchers.IO) {
        val text = open("surum.json").use { it.body!!.string() }
        val info = try {
            val o = JSONObject(text)
            val files = o.getJSONObject("files")
            val abi = config.abis.firstOrNull { files.has(it) } ?: throw IOException("Bu telefonun işlemcisi için güncelleme yok.")
            val f = files.getJSONObject(abi)
            UpdateInfo(o.getInt("versionCode"), o.getString("versionName"), o.optString("notes"), f.getString("file"), f.getLong("size"), f.getString("sha256").lowercase())
        } catch (e: JSONException) { throw IOException("Güncelleme bilgisi okunamadı.", e) }
        if (!FILE_NAME.matches(info.file) || info.size !in 1..MAX_SIZE) throw IOException("Güncelleme bilgisi geçersiz.")
        if (info.versionCode > config.versionCode) info else { dir.deleteRecursively(); null }
    }

    suspend fun download(info: UpdateInfo, onProgress: (Float) -> Unit): File = withContext(Dispatchers.IO) {
        val target = File(dir, info.file)
        if (target.length() == info.size && sha256(target) == info.sha256) return@withContext target
        dir.deleteRecursively(); dir.mkdirs()
        if (dir.usableSpace < info.size * 2) throw IOException("Telefonda yeterli boş alan yok.")
        val part = File(dir, "indiriliyor")
        try {
            open(info.file).use { r ->
                part.outputStream().use { out ->
                    val input = r.body!!.byteStream(); val buffer = ByteArray(64 * 1024); var total = 0L
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        ensureActive()
                        total += n
                        if (total > info.size) break
                        out.write(buffer, 0, n); onProgress(total.toFloat() / info.size)
                    }
                }
            }
            if (part.length() != info.size || sha256(part) != info.sha256) throw IOException("İndirilen güncelleme eksik veya bozuk.")
            if (!part.renameTo(target)) throw IOException("Güncelleme dosyası kaydedilemedi.")
            target
        } finally { part.delete() }
    }

    fun installIntent(file: File): Intent = Intent(Intent.ACTION_VIEW)
        .setDataAndType(FileProvider.getUriForFile(context, "${context.packageName}.dosya", file), "application/vnd.android.package-archive")
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)

    private fun open(name: String): Response {
        val r = client.newCall(Request.Builder().url("${config.baseUrl.trimEnd('/')}/$name").header("Cache-Control", "no-cache").build()).execute()
        if (!r.isSuccessful) { r.close(); throw IOException("Güncelleme sunucusu yanıt vermedi (${r.code}).") }
        return r
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { i -> val b = ByteArray(64 * 1024); while (true) { val n = i.read(b); if (n < 0) break; digest.update(b, 0, n) } }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private companion object {
        val FILE_NAME = Regex("[A-Za-z0-9][A-Za-z0-9._-]*\\.apk")
        const val MAX_SIZE = 400L * 1024 * 1024
    }
}

sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data object Current : UpdateState
    data class Available(val info: UpdateInfo) : UpdateState
    data class Downloading(val info: UpdateInfo, val fraction: Float) : UpdateState
    data class Ready(val info: UpdateInfo, val file: File) : UpdateState
    data class Failed(val message: String) : UpdateState
}

@Singleton
class UpdateCenter @Inject constructor(private val updater: Updater) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state
    val enabled get() = updater.enabled
    private var job: Job? = null

    /** [quiet] açılıştaki denetimdir: hata ve "güncel" iletisi göstermez. */
    fun check(quiet: Boolean, skipped: Int = 0) {
        if (!enabled || _state.value is UpdateState.Downloading || _state.value is UpdateState.Ready || _state.value is UpdateState.Checking) return
        job = scope.launch {
            _state.value = UpdateState.Checking
            _state.value = try {
                val info = updater.check()
                when { info == null -> if (quiet) UpdateState.Idle else UpdateState.Current; quiet && info.versionCode == skipped -> UpdateState.Idle; else -> UpdateState.Available(info) }
            } catch (e: CancellationException) { throw e } catch (e: Exception) { if (quiet) UpdateState.Idle else UpdateState.Failed(message(e)) }
        }
    }

    fun download() {
        val info = (_state.value as? UpdateState.Available)?.info ?: return
        job = scope.launch {
            _state.value = UpdateState.Downloading(info, 0f)
            _state.value = try { UpdateState.Ready(info, updater.download(info) { f -> _state.value = UpdateState.Downloading(info, f) }) }
            catch (e: CancellationException) { throw e } catch (e: Exception) { UpdateState.Failed(message(e)) }
        }
    }

    fun dismiss() { job?.cancel(); _state.value = UpdateState.Idle }
    fun installIntent(file: File) = updater.installIntent(file)

    private fun message(e: Exception) = when (e) {
        is java.net.UnknownHostException, is java.net.ConnectException, is java.net.SocketTimeoutException -> "İnternet bağlantısı kurulamadı."
        else -> e.message ?: "Güncelleme başarısız."
    }
}
