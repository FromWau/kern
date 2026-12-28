package com.fromwau.kern.logger

import com.fromwau.kern.result.Result

internal actual inline fun <T> orWithoutRoom(call: () -> T, failed: (Throwable) -> T): T = try {
    call()
} catch (e: dynamic) {
    failed(e)
}

internal actual inline val Throwable.isNoRoom: Boolean
    get() = asDynamic().constructor === js("RangeError")

internal actual inline val Result<*, *>.isErrorWithoutCall: Boolean
    get() = asDynamic().constructor === Result.Error::class.js

// Eight sinks at a time, and more than most loggers have, without going round. Past them a throw may leave the rest
// uncounted. One variable for all, and no ++, which takes another: each makes the frame of every log function larger.
@Suppress("NOTHING_TO_INLINE")
internal actual inline fun countNoRoom(counters: Array<IntArray?>, first: Int, writer: IntArray?) {
    var index = first
    var counter: IntArray?
    while (index < counters.size) {
        counter = counters[index]
        if (counter != null && counter !== writer) counter[0] = counter[0] + 1
        counter = counters.at(index + 1)
        if (counter != null && counter !== writer) counter[0] = counter[0] + 1
        counter = counters.at(index + 2)
        if (counter != null && counter !== writer) counter[0] = counter[0] + 1
        counter = counters.at(index + 3)
        if (counter != null && counter !== writer) counter[0] = counter[0] + 1
        counter = counters.at(index + 4)
        if (counter != null && counter !== writer) counter[0] = counter[0] + 1
        counter = counters.at(index + 5)
        if (counter != null && counter !== writer) counter[0] = counter[0] + 1
        counter = counters.at(index + 6)
        if (counter != null && counter !== writer) counter[0] = counter[0] + 1
        counter = counters.at(index + 7)
        if (counter != null && counter !== writer) counter[0] = counter[0] + 1
        index += 8
        if (index >= counters.size) break
    }
}

/** The element at [index]; null past the end, where JS itself has undefined. */
@Suppress("NOTHING_TO_INLINE")
internal inline fun Array<IntArray?>.at(index: Int): IntArray? = asDynamic()[index]
