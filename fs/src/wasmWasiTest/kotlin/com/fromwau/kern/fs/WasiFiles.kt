package com.fromwau.kern.fs

import kotlinx.io.files.Path

internal actual fun Path.symlinkHolding(target: String): Path = also { symlinkAt(it, target) }

// Preview1 has no call that starts a program.
internal actual val programsRunHere: Boolean = false
