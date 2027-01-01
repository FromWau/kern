package com.fromwau.kern.crash.screen

internal actual inline fun <T> withoutInterrupt(block: () -> T): T {
    val isInterrupted = Thread.interrupted()
    try {
        return block()
    } finally {
        if (isInterrupted) Thread.currentThread().interrupt()
    }
}
