package com.nova.downloader.patch

import java.io.File

/**
 * Yayın betiği çağırır. NOVA_YAMA klasöründe yeni APK'lar, "eski" alt klasöründe <sürüm kodu>_<işlemci>.apk adlı eskiler bulunur.
 * Her eski APK için yeni APK'nın adıyla başlayan bir .yama dosyası üretir.
 */
fun main() {
    val dir = File(System.getenv("NOVA_YAMA") ?: error("NOVA_YAMA verilmedi."))
    for (old in dir.resolve("eski").listFiles().orEmpty().filter { it.extension == "apk" }.sorted()) {
        val (code, abi) = old.nameWithoutExtension.split('_', limit = 2)
        val new = dir.listFiles().orEmpty().single { it.name.endsWith("-$abi.apk") }
        val patch = File(dir, "${new.nameWithoutExtension}-$code.yama")
        val start = System.nanoTime()
        PatchBuilder.create(old, new, patch)
        println("${patch.name} ${patch.length()} bayt, tam dosya ${new.length()} bayt, ${(System.nanoTime() - start) / 1_000_000_000} sn")
    }
}
