@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.env

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.toKString
import platform.Foundation.NSProcessInfo
import platform.posix.getenv

internal actual fun variableHere(name: String): String? = getenv(name)?.toKString()

// Only macOS's bindings expose the live list (`_NSGetEnviron`); Foundation's launch list, the one every Apple target
// has, gives the names, and each value is read live, so a variable removed since is left out.
internal actual fun variablesHere(): Map<String, String> = buildMap {
    for (name in NSProcessInfo.processInfo.environment.keys) {
        if (name !is String) continue
        SystemVariables[name]?.let { put(name, it) }
    }
}
