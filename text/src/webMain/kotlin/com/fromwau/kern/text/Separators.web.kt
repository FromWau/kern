@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.text

// A browser has no platform, so only Node on Windows treats a backslash as a separator.
internal actual val backslashSeparates: Boolean = separatesAtBackslash(nodePlatformOrNull())

internal fun separatesAtBackslash(platform: String?): Boolean = platform == "win32"

private fun nodePlatformOrNull(): String? = js(
    "typeof process !== 'undefined' && process.versions != null && typeof process.versions.node === 'string' " +
        "? process.platform : null",
)
