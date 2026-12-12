package com.fromwau.kern.fs

import kotlinx.io.files.Path

internal actual fun probePath(path: Path): PathProbe = TODO("Node: Task 2")

internal actual val kotlinxFollowsLinks: Boolean
    get() = TODO("Node: Task 2")

// Read before the gate, so it calls no Node. Node: Task 2 checks a Windows host, where a look at a named pipe connects.
internal actual val typeBeforeOpen: Boolean = true

// Node spells every path in UTF-8, and refusedName turns away a lone surrogate first; read before the gate, too.
internal actual fun String.isUnencodablePath(): Boolean = false
