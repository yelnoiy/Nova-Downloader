package com.nova.downloader.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Bilgisayardaki Java kaçışsız "}" işaretini kabul eder, Android'in motoru (ICU) ise uygulamayı çökertir. Kaynaktaki kalıplar buna karşı taranır. */
class AndroidRegexTest {
    private fun bad(p: String): Boolean {
        var i = 0; var inSet = false; var open = false
        while (i < p.length) {
            when (val c = p[i]) {
                '\\' -> i++
                '[' -> inSet = true
                ']' -> inSet = false
                '{' -> if (!inSet) { if (!Regex("\\{\\d+(,\\d*)?\\}.*", RegexOption.DOT_MATCHES_ALL).matches(p.substring(i))) return true; open = true }
                '}' -> if (!inSet) { if (!open) return true; open = false }
                else -> Unit
            }
            i++
        }
        return false
    }

    @Test fun `kaliplar Android'de de gecerli`() {
        assertTrue(bad("[\\[(]?\\{kalite}[])]?")); assertTrue(!bad("\\{x\\}a{2,3}[{}]"))
        val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "settings.gradle.kts").exists() }
        val literal = Regex("Regex\\(\"(?!\"\")((?:[^\"\\\\]|\\\\.)*)\"|Regex\\(\"\"\"(.*?)\"\"\"")
        var count = 0
        val found = root.walk().onEnter { it.name !in setOf("build", ".gradle", ".git", "test") }.filter { it.extension == "kt" }.flatMap { f ->
            literal.findAll(f.readText()).map { m -> m.groupValues[2].ifEmpty { m.groupValues[1].replace(Regex("\\\\(.)"), "$1") } }.onEach { count++ }.filter(::bad).map { "${f.name}: $it" }.toList()
        }.toList()
        assertEquals(emptyList<String>(), found); assertTrue("taranan $count", count > 30)
    }
}
