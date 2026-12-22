package com.fromwau.kern.logger

import kotlin.time.TimeMark
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

internal actual fun sinkDispatcher(): CoroutineDispatcher = Dispatchers.Default

internal actual val hasThreads: Boolean = false

internal actual fun parkUntil(thread: ParkableThread, limit: TimeMark, isDone: () -> Boolean): Unit =
    error("no thread waits here")

// One thread, and a sink's write never suspends, so no other write can run while this is set.
internal actual var currentWriter: InstalledSink? = null

internal actual var fieldsRun: FieldsRun? = null

internal actual fun keepInterrupt(thrown: Throwable): Unit = Unit

internal actual fun threadMayWait(): Boolean = false

internal actual fun currentParkableThread(): ParkableThread = error("no thread waits here")
