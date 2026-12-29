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
