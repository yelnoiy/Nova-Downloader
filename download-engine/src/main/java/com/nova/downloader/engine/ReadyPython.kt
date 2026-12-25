package com.nova.downloader.engine

import org.json.JSONArray
import java.io.File
import java.io.IOException
import java.io.InputStream
import kotlin.concurrent.thread

/**
 * yt-dlp'yi önceden yükleyip iş bekleyen tek kullanımlık süreç. Telefonda yt-dlp'nin açılması saniyeler sürer;
 * bu bekleme böylece bağlantı yapıştırılmadan önce geçer. Uygulama kapanırsa giriş akışı biter ve süreç kendiliğinden çıkar.
 */
class ReadyPython(python: String, script: File, ytDlp: File, env: Map<String, String> = emptyMap()) {
    data class Output(val code: Int, val out: String, val err: String, /** false: süreç işi hiç alamadı; başka yolla denenebilir. */ val accepted: Boolean)

    private val process: Process
    private val out = StringBuffer()
    private val err = StringBuffer()
    @Volatile private var listener: ((String) -> Unit)? = null
    private val readers: List<Thread>

    init {
        if (!script.isFile || script.readText() != SCRIPT) script.writeText(SCRIPT)
        process = ProcessBuilder(python, script.path, ytDlp.path).apply { environment().putAll(env) }.start()
        readers = listOf(read(process.inputStream, out) { listener?.invoke(it) }, read(process.errorStream, err) {})
    }

    val alive get() = process.isAlive

    /** Süreç bitene kadar bekler; iş parçacığı kesilirse [InterruptedException] atar, süreci [close] kapatır. */
    fun run(args: List<String>, onLine: ((String) -> Unit)? = null): Output {
        listener = onLine
        try { process.outputStream.use { it.write((JSONArray(args).toString() + "\n").toByteArray()) } } catch (e: IOException) { /* Süreç ölmüş; aşağıda anlaşılır. */ }
        readers.forEach { it.join() }
        val code = process.waitFor()
        val text = err.toString()
        return Output(code, out.toString(), text.replace("$ACCEPTED\n", ""), ACCEPTED in text)
    }

    fun close() = process.destroy()

    private fun read(input: InputStream, into: StringBuffer, onLine: (String) -> Unit) = thread(isDaemon = true) {
        try { input.bufferedReader().forEachLine { into.append(it).append('\n'); onLine(it) } } catch (e: IOException) { /* Süreç kapatıldı. */ }
    }

    companion object {
        private const val ACCEPTED = "ZEMBIL-IS-ALINDI"
        /** Kapatılınca başlattığı ffmpeg gibi alt süreçleri de kapatır. */
        private val SCRIPT = """
            |import json, os, signal, sys
            |if hasattr(os, 'setsid'):
            |    try:
            |        os.setsid()
            |        signal.signal(signal.SIGTERM, lambda *_: os.killpg(0, signal.SIGKILL))
            |    except OSError:
            |        pass
            |sys.path.insert(0, sys.argv[1])
            |import yt_dlp
            |try:
            |    import yt_dlp.extractor.youtube, yt_dlp.extractor.instagram, yt_dlp.extractor.generic
            |except ImportError:
            |    pass
            |line = sys.stdin.buffer.readline()
            |if line:
            |    print('$ACCEPTED', file=sys.stderr, flush=True)
            |    yt_dlp.main(json.loads(line.decode('utf-8')))
            |""".trimMargin()
    }
}
