package com.fromwau.kern.process

import com.fromwau.kern.host.isNode

internal actual fun exitHere(code: Int): Nothing {
    if (!isNode()) throw UnsupportedOperationException("A browser page has no process to end")
    processExit(code)
    error("process.exit returned")
}
