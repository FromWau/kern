package com.fromwau.kern.env

import com.fromwau.kern.path.OsString
import platform.Foundation.NSProcessInfo

internal actual fun variableHere(name: String): OsString? = getenvBytes(name)

// Only macOS's bindings expose the live list (`_NSGetEnviron`); Foundation's launch list, the one every Apple target
// has, gives the names, and each value is read live, so a variable removed since is left out.
internal actual fun variablesHere(): Map<OsString, OsString> = buildMap {
    for (name in NSProcessInfo.processInfo.environment.keys) {
        if (name !is String) continue
        getenvBytes(name)?.let { put(OsString(name), it) }
    }
}
