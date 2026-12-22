package com.fromwau.kern.logger

private val writer = ThreadLocal<InstalledSink?>()

internal actual var currentWriter: InstalledSink?
    get() = writer.get()
    set(value) = writer.set(value)

private val loggerLockHeld = ThreadLocal<Boolean>()

internal actual var holdsLoggerLock: Boolean
    get() = loggerLockHeld.get() == true
    set(value) = loggerLockHeld.set(value)
