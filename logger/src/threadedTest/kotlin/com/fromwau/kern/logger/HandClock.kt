package com.fromwau.kern.logger

import kotlin.time.AbstractLongTimeSource
import kotlin.time.Duration
import kotlin.time.DurationUnit
import kotlinx.atomicfu.atomic

/** A clock that only [advance] moves, on any thread, so a machine that stalls takes no time by it. */
internal class HandClock : AbstractLongTimeSource(DurationUnit.NANOSECONDS) {
    private val now = atomic(0L)

    override fun read(): Long = now.value

    fun advance(by: Duration) {
        val _ = now.addAndGet(by.inWholeNanoseconds)
    }
}
