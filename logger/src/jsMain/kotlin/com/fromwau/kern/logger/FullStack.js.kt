package com.fromwau.kern.logger

internal actual inline fun <T> orWithoutRoom(call: () -> T, failed: () -> T): T = try {
    call()
} catch (_: dynamic) {
    failed()
}
