package com.fromwau.kern.fs

// Kotlin/Native hands the system every path in UTF-8, which spells any text without half a surrogate pair.
internal actual fun String.isUnencodablePath(): Boolean = false
