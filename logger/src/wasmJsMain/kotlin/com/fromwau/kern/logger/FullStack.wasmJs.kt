package com.fromwau.kern.logger

import com.fromwau.kern.result.Result

internal actual inline fun <T> orWithoutRoom(call: () -> T, failed: (Throwable) -> T): T = try {
    call()
} catch (e: Throwable) {
    failed(e)
}

internal actual inline val Result<*, *>.isErrorWithoutCall: Boolean
    get() = this is Result.Error

// The engine ends the program there instead.
@Suppress("UnusedReceiverParameter")
internal actual inline val Throwable.isNoRoom: Boolean
    get() = false
