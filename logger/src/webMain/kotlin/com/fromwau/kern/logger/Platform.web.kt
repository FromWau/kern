package com.fromwau.kern.logger

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

internal actual fun sinkDispatcher(): CoroutineDispatcher = Dispatchers.Default

internal actual fun <T> runBlockingOrNull(block: suspend () -> T): T? = null

// One thread, and a sink's write never suspends, so no other write can run while this is set.
internal actual var currentWriter: InstalledSink? = null

internal actual var holdsLoggerLock: Boolean = false

internal actual fun threadMayWait(): Boolean = false

internal actual fun currentParkableThread(): ParkableThread = error("no thread waits here")

internal actual fun <T> puttingOffInterrupt(keepThrown: Boolean, block: () -> T): T = block()
