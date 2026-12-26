package com.nova.downloader

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nova.downloader.core.ThemeMode
import com.nova.downloader.ui.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Bulanıklık donanım çizimiyle görünür. Kırılmayı test motoru efekt olarak desteklemez; onu ui modülündeki LensTest çizer. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = android.app.Application::class, qualifiers = "w400dp-h500dp-xhdpi")
class GlassTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private fun shoot(name: String) { rule.waitForIdle(); rule.activity.glassShot(name) { rule.runOnUiThread(it) } }

    private fun sample(theme: ThemeMode) = rule.setContent {
        NovaTheme(theme) {
            val b = rememberBackdrop()
            Box(Modifier.fillMaxSize()) {
                Column(Modifier.fillMaxSize().backdropSource(b, true).ambient().padding(12.dp), Arrangement.spacedBy(10.dp)) {
                    repeat(9) { i -> Row(Modifier.fillMaxWidth().height(44.dp).background(listOf(NarLight, Color(0xFFCBEE85), Color(0xFF8FD6E6), Color(0xFFF8CB5F))[i % 4], RoundedCornerShape(12.dp)).padding(8.dp)) { Text("Satır $i kırılma denemesi", color = Ink, fontSize = 18.sp) } }
                }
                Box(Modifier.align(Alignment.Center).padding(12.dp).fillMaxWidth().height(110.dp).liquidGlass(b, CardShape, 26.dp), Alignment.Center) { Text("Kart", color = nova.text) }
                Box(Modifier.align(Alignment.BottomCenter).padding(12.dp).fillMaxWidth().height(70.dp).liquidGlass(b, CircleShape, 35.dp), Alignment.Center) { Text("Çubuk", color = nova.text) }
            }
        }
    }

    @Test fun `koyu cam`() { sample(ThemeMode.DARK); shoot("cam-koyu") }
    @Test fun `acik cam`() { sample(ThemeMode.LIGHT); shoot("cam-acik") }
}
