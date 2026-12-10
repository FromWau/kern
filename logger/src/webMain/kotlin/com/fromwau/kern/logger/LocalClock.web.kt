package com.fromwau.kern.logger

internal actual fun systemLocalClock(): LocalClock = kotlinxSystemClock()

internal actual fun Throwable.isPlatformZoneFailure(): Boolean = false
