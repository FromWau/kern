@file:OptIn(ExperimentalComposeUiApi::class)

package com.fromwau.kern.crash.screen

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.awtClipboard
import java.awt.datatransfer.StringSelection

internal actual suspend fun Clipboard.putText(text: String): Boolean {
    // Without a system clipboard setClipEntry does nothing and does not say so.
    if (awtClipboard == null) return false
    return try {
        setClipEntry(ClipEntry(StringSelection(text)))
        true
    } catch (_: IllegalStateException) {
        // Another program holds the clipboard open, as Windows allows.
        false
    }
}
