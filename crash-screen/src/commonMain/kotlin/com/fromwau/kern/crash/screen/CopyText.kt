package com.fromwau.kern.crash.screen

import androidx.compose.ui.platform.Clipboard

/**
 * Puts [text] on the clipboard, and returns false where the platform says that it did not get there. Compose has no
 * common way to make a clipboard entry, and on some platforms its own drops a text without a word.
 */
internal expect suspend fun Clipboard.putText(text: String): Boolean
