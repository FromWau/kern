package com.fromwau.kern.logger

import java.time.DateTimeException

// The JVM reads TZ itself when it starts, the Java way.
internal actual fun systemLocalClock(): LocalClock = kotlinxSystemClock()

// ZoneId.systemDefault() throws DateTimeException for a default zone id it has no rules for.
internal actual fun Throwable.isPlatformZoneFailure(): Boolean = this is DateTimeException
