@file:OptIn(ExperimentalAtomicApi::class)

package com.fromwau.kern.exec

import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi

/** Called at each [ChildStep] of the children started while it is set: a test throws from it as a bug in kern would. */
internal val testProbe = AtomicReference<((ChildStep) -> Unit)?>(null)

/**
 * Writes the stdin of each child started while it is set, in place of the system, on the thread that would. A test
 * fails the write with it: it returns null when done, or the failure.
 */
internal val testStdinWrite = AtomicReference<((ByteArray) -> ExecError.StdinFailed?)?>(null)
