package com.nova.downloader.patch

import com.nova.downloader.core.ApkPatch
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import kotlin.random.Random

class PatchTest {
    @get:Rule val tmp = TemporaryFolder()
    private fun file(b: ByteArray): File = tmp.newFile().apply { writeBytes(b) }
    private fun round(old: ByteArray, new: ByteArray): Int {
        val patch = file(PatchBuilder(old, new).build()); val out = tmp.newFile()
        ApkPatch.apply(file(old), patch, out); assertArrayEquals(new, out.readBytes()); return patch.length().toInt()
    }

    @Test fun `ekleme silme tasima ve kucuk degisiklikler`() {
        val r = Random(4); val old = r.nextBytes(400_000)
        val moved = old.copyOfRange(200_000, 400_000) + r.nextBytes(5_000) + old.copyOfRange(0, 150_000)
        for (i in 0 until moved.size step 97) moved[i] = (moved[i] + 1).toByte()
        val n = round(old, moved); assertTrue("$n", n < 20_000)
        assertTrue(round(old, old) < 100)
    }

    @Test fun `uc durumlar`() {
        val r = Random(5); val x = r.nextBytes(5000); val zero = ByteArray(300_000)
        for ((a, b) in listOf(ByteArray(0) to x, x to ByteArray(0), ByteArray(3) to ByteArray(5), x to x.copyOf(4999), zero to zero + x + zero, zero + x to x + zero, x to r.nextBytes(7000))) round(a, b)
        repeat(300) { val a = ByteArray(r.nextInt(400)) { r.nextInt(3).toByte() }; val b = ByteArray(r.nextInt(400)) { r.nextInt(3).toByte() }; round(a, b); round(a, a.copyOf(a.size / 2) + b + a) }
    }

    @Test fun `bozuk yama ve yanlis eski dosya reddedilir`() {
        val old = Random(6).nextBytes(100_000); val patch = PatchBuilder(old, old.copyOfRange(50_000, 100_000) + old).build()
        for ((o, p) in listOf(old to patch.copyOf(patch.size - 3), old to ByteArray(80), old to ByteArray(3), old.copyOf(40_000) to patch))
            try { ApkPatch.apply(file(o), file(p), tmp.newFile()); fail() } catch (_: IOException) { }
    }
}
