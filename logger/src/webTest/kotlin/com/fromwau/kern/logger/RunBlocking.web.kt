package com.fromwau.kern.logger

internal actual fun <T> runBlockingOrNull(block: suspend () -> T): T? = null
