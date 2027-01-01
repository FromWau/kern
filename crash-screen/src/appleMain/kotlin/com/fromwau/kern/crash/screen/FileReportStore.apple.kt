package com.fromwau.kern.crash.screen

// A native thread has no interrupt.
internal actual inline fun <T> withoutInterrupt(block: () -> T): T = block()
