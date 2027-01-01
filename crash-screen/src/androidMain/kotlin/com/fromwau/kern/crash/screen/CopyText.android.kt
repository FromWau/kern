package com.fromwau.kern.crash.screen

import android.content.ClipData
import androidx.compose.ui.platform.AndroidClipboard
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import kotlinx.coroutines.CancellationException

internal actual suspend fun Clipboard.putText(text: String): Boolean = try {
    setClipEntry(ClipEntry(ClipData.newPlainText(CLIP_LABEL, text)))
    // Android drops the text without a throw where the user or a policy denies the app the clipboard.
    this !is AndroidClipboard || clipboardManager.primaryClipDescription?.label?.toString() == CLIP_LABEL
} catch (e: CancellationException) {
    // A RuntimeException too, which the next catch would take for a text too large.
    throw e
} catch (_: RuntimeException) {
    // A text too large for one call to the system.
    false
}

private const val CLIP_LABEL = "Crash report"
