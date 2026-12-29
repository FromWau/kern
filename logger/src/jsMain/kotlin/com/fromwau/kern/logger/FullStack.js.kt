package com.fromwau.kern.logger

import com.fromwau.kern.result.Result

internal actual inline fun <T> orWithoutRoom(call: () -> T, failed: (Throwable) -> T): T = try {
    call()
} catch (e: dynamic) {
    failed(e)
}

// Firefox throws an InternalError, which no other engine has.
internal actual inline val Throwable.isNoRoom: Boolean
    get() = asDynamic().constructor === js("RangeError") ||
        js("typeof InternalError !== 'undefined'") && asDynamic().constructor === js("InternalError")

internal actual inline val Result<*, *>.isErrorWithoutCall: Boolean
    get() = asDynamic().constructor === Result.Error::class.js
