package com.fromwau.kern.crash.screen

import android.content.ClipData
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard

internal actual suspend fun Clipboard.putText(text: String): Boolean = try {
    setClipEntry(ClipEntry(ClipData.newPlainText("Crash report", text)))
    true
} catch (_: RuntimeException) {
    // The system refuses a text too large for one call to it, and a device may forbid the clipboard.
    false
}
