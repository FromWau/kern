@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.env

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.toKString
import platform.Foundation.NSProcessInfo
import platform.posix.getenv

public actual object SystemVariables : Variables {
    // getenv matches a name up to its "=", so "A=B" would read A's value if it starts with "B=".
    actual override fun get(name: String): String? = if (isVariableName(name)) getenv(name)?.toKString() else null

    // Only macOS's bindings expose the live list (`_NSGetEnviron`); Foundation's launch list, the one every Apple
    // target has, gives the names, and each value is read live, so a variable removed since is left out.
    actual override fun all(): Map<String, String> = buildMap {
        for (name in NSProcessInfo.processInfo.environment.keys) {
            if (name !is String) continue
            SystemVariables[name]?.let { put(name, it) }
        }
    }
}
