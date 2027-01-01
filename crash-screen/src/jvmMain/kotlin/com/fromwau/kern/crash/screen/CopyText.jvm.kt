@file:OptIn(ExperimentalComposeUiApi::class)

package com.fromwau.kern.crash.screen

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.awtClipboard
import kotlinx.coroutines.CancellationException
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection
import java.awt.datatransfer.UnsupportedFlavorException
import java.io.IOException

internal actual suspend fun Clipboard.putText(text: String): Boolean {
    // Without a system clipboard setClipEntry does nothing and does not say so.
    val system = awtClipboard ?: return false
    return try {
        setClipEntry(ClipEntry(StringSelection(text)))
        // Read back, as AWT does not say so either where the X server refuses.
        system.getData(DataFlavor.stringFlavor) == text
    } catch (e: CancellationException) {
        // An IllegalStateException too, which the next catch would take for a busy clipboard.
        throw e
    } catch (_: IllegalStateException) {
        // Another program holds the clipboard open, as Windows allows.
        false
    } catch (_: UnsupportedFlavorException) {
        false
    } catch (_: IOException) {
        false
    }
}
