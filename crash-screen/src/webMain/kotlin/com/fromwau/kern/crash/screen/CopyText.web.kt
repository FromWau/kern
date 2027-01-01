@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.crash.screen

import androidx.compose.ui.platform.Clipboard
import kotlinx.coroutines.await
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.js.Promise
import kotlin.js.js

// Past Compose's clipboard, which only writes a line to the console where the page has no clipboard.
internal actual suspend fun Clipboard.putText(text: String): Boolean = writeText(text).await() != null

/** Resolves to null where the page may not write, or has no clipboard, as one not served over HTTPS. */
private fun writeText(text: String): Promise<JsAny?> = js(
    """(globalThis.navigator && globalThis.navigator.clipboard
        ? globalThis.navigator.clipboard.writeText(text).then(
            function () { return true; },
            function () { return null; })
        : Promise.resolve(null))""",
)
