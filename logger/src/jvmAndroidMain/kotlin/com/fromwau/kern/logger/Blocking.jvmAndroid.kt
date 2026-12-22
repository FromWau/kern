package com.fromwau.kern.logger

import kotlinx.coroutines.runBlocking

internal actual fun <T> runBlockingOrNull(block: suspend () -> T): T? {
    // runBlocking ends at once on an interrupted thread, so the interrupt is put off until the block has finished.
    var interrupted = Thread.interrupted()
    try {
        while (true) {
            try {
                return runBlocking { block() }
            } catch (_: InterruptedException) {
                interrupted = true
            }
        }
    } finally {
        if (interrupted) Thread.currentThread().interrupt()
    }
}

internal actual fun threadMayWait(): Boolean = !Thread.currentThread().isInterrupted

internal actual fun <T> puttingOffInterrupt(keepThrown: Boolean, block: () -> T): T {
    var interrupted = Thread.interrupted()
    try {
        return block()
    } catch (e: InterruptedException) {
        if (keepThrown) interrupted = true
        throw e
    } finally {
        if (interrupted) Thread.currentThread().interrupt()
    }
}
