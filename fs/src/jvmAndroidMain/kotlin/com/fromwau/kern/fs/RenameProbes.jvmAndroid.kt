package com.fromwau.kern.fs

// Both rename with rename(2), the JVM itself and Android through java.nio's ATOMIC_MOVE.
internal actual val renameReplacesAtomically: Boolean = true
