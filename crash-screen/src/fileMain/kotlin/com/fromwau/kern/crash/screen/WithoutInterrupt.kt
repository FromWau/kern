package com.fromwau.kern.crash.screen

/**
 * Runs [block] with this thread's interrupt put aside and set again after. A thread may crash interrupted, and the
 * file channels of Java refuse to read or write on such a thread.
 */
internal expect inline fun <T> withoutInterrupt(block: () -> T): T
