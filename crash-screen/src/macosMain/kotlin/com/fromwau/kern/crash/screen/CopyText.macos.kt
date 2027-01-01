package com.fromwau.kern.crash.screen

import androidx.compose.ui.platform.Clipboard
import platform.AppKit.NSPasteboard
import platform.AppKit.NSPasteboardTypeString

// Past Compose's clipboard, which neither clears the pasteboard before it writes, as AppKit asks for, nor says whether
// the write worked.
internal actual suspend fun Clipboard.putText(text: String): Boolean {
    val pasteboard = NSPasteboard.generalPasteboard
    val _ = pasteboard.clearContents()
    return pasteboard.setString(text, forType = NSPasteboardTypeString)
}
