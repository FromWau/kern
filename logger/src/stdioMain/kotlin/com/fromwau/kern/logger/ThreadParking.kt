@file:OptIn(ExperimentalThreadBlockingApi::class)

package com.fromwau.kern.logger

import kotlin.time.Duration
import kotlinx.atomicfu.locks.ExperimentalThreadBlockingApi
import kotlinx.atomicfu.locks.ParkingHandle
import kotlinx.atomicfu.locks.ParkingSupport

internal actual val hasThreads: Boolean = true

internal actual fun currentParkableThread(): ParkableThread = HandleThread(ParkingSupport.currentThreadHandle())

private class HandleThread(private val handle: ParkingHandle) : ParkableThread {
    override fun park(limit: Duration) = ParkingSupport.park(limit)

    override fun unpark() = ParkingSupport.unpark(handle)
}
