@file:OptIn(ExperimentalAtomicApi::class)

package com.fromwau.kern.exec

import kotlin.concurrent.atomics.ExperimentalAtomicApi

/** Runs [start] with [probe] as the [testProbe] of the children it starts. */
internal fun <T> probing(
    probe: (ChildStep) -> Unit,
    start: () -> T,
): T {
    testProbe.store(probe)
    try {
        return start()
    } finally {
        testProbe.store(null)
    }
}

/**
 * Runs [block] with the stdin of each child it starts written by [write] in place of the system. [write] returns null
 * when done, or the failure.
 */
internal fun <T> withStdinWrittenBy(
    write: (ByteArray) -> ExecError.StdinFailed?,
    block: () -> T,
): T {
    testStdinWrite.store(write)
    try {
        return block()
    } finally {
        testStdinWrite.store(null)
    }
}
