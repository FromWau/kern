package com.fromwau.kern.logger

import kotlinx.coroutines.runBlocking

internal actual fun <T> runBlockingOrNull(block: suspend () -> T): T? = runBlocking { block() }

internal actual fun threadMayWait(): Boolean = true

internal actual fun <T> puttingOffInterrupt(keepThrown: Boolean, block: () -> T): T = block()
