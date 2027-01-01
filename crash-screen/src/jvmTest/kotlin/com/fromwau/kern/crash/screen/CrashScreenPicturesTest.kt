@file:OptIn(ExperimentalTestApi::class)

package com.fromwau.kern.crash.screen

import androidx.compose.runtime.Composable
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runSkikoComposeUiTest
import androidx.compose.ui.unit.Density
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertTrue

/** Draws the screen to PNG files in `build/screens`, to be looked at. */
class CrashScreenPicturesTest {
    @Test
    fun `light window`() = picture("light", Size(760f, 560f)) { Screen(dark = false) }

    @Test
    fun `dark window`() = picture("dark", Size(760f, 560f)) { Screen(dark = true) }

    @Test
    fun `wide window`() = picture("wide", Size(1920f, 1080f)) { Screen(dark = true) }

    @Test
    fun `phone 360 dp wide`() = picture("phone", Size(720f, 1440f), Density(2f)) { Screen(dark = false) }

    @Test
    fun `phone with a font twice as large`() =
        picture("phone-large-font", Size(720f, 1440f), Density(density = 2f, fontScale = 2f)) { Screen(dark = true) }

    @Test
    fun `phone at the next start`() = picture("phone-continue", Size(720f, 1440f), Density(2f)) {
        CrashTheme(dark = false) {
            CrashScreen(REPORT, onClose = {}, closeLabel = "Continue")
        }
    }

    @Composable
    private fun Screen(dark: Boolean) {
        CrashTheme(dark) {
            CrashScreen(REPORT, onRestart = {}, onClose = {})
        }
    }

    private fun picture(
        name: String,
        size: Size,
        density: Density = Density(1f),
        content: @Composable () -> Unit,
    ) = runSkikoComposeUiTest(size, density) {
        setContent(content)
        val file = File("build/screens/$name.png")
        val _ = file.parentFile.mkdirs()
        assertTrue(ImageIO.write(captureToImage().toAwtImage(), "png", file))
    }
}
