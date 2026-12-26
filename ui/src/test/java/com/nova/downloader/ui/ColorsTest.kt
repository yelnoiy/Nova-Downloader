package com.nova.downloader.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import com.nova.downloader.core.Accent
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ColorsTest {
    private fun contrast(a: Color, b: Color): Float { val x = a.luminance(); val y = b.luminance(); return (maxOf(x, y) + .05f) / (minOf(x, y) + .05f) }

    @Test fun `her renkte yazilar okunur`() {
        for (a in Accent.entries) for (dark in listOf(true, false)) {
            val c = novaColors(a, dark, RuntimeEnvironment.getApplication()); val w = "$a $dark"
            for ((n, p) in mapOf("yazı" to (c.text to c.bg), "yüzey" to (c.text to c.surface), "soluk" to (c.muted to c.bg), "düğme" to (c.onAccent to c.accent), "vurgu" to (c.accentText to c.bg), "vurgu yüzey" to (c.accentText to c.surface),
                "vurgu zemin" to (c.accentText to c.accentSoft), "pano üst" to (Cream to c.heroLight), "pano alt" to (Cream to c.heroDeep), "pano düğmesi" to (Ink to c.spark))) contrast(p.first, p.second).let { assertTrue("$w $n $it", it >= 4.4f) }
        }
    }

    @Test fun `nar rengi degismedi`() { val c = novaColors(Accent.NAR, true, RuntimeEnvironment.getApplication()); assertEquals(NarLight, c.heroLight); assertEquals(Pistachio, c.spark) }
}
