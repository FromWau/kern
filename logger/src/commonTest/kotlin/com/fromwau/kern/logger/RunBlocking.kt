package com.fromwau.kern.logger

/** Runs [block] to completion on this thread, or returns null at once where a thread cannot wait (JS, Wasm). */
internal expect fun <T> runBlockingOrNull(block: suspend () -> T): T?
