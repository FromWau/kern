@file:OptIn(ExperimentalComposeUiApi::class)

package com.fromwau.kern.crash.screen

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard

internal actual suspend fun Clipboard.putText(text: String): Boolean {
    setClipEntry(ClipEntry.withPlainText(text))
    // UIPasteboard does not report a failure.
    return true
}
