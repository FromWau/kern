package com.fromwau.kern.crash.screen

import androidx.compose.ui.platform.Clipboard

/**
 * Puts [text] on the system's clipboard, and returns false where it is known not to have got there. Compose has no
 * common way to make a clipboard entry, and on some platforms its own clipboard drops a text without a word; macOS and
 * the web therefore go past this one.
 */
internal expect suspend fun Clipboard.putText(text: String): Boolean
