package com.fromwau.kern.logger

/**
 * Runs [call], or [failed] once that threw anything, with no call of its own in between: there may be no room for one.
 * On JS the check that a `catch` makes for a [Throwable] is such a call.
 */
internal expect inline fun <T> orWithoutRoom(call: () -> T, failed: () -> T): T
