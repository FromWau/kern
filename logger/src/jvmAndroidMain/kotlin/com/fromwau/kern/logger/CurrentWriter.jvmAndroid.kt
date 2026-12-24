package com.fromwau.kern.logger

private val writer = ThreadLocal<InstalledSink?>()

internal actual var currentWriter: InstalledSink?
    get() = writer.get()
    set(value) = writer.set(value)

private val reporting = ThreadLocal<Boolean?>()

internal actual var isReporting: Boolean
    get() = reporting.get() == true
    set(value) = reporting.set(value)

private val runOfFields = ThreadLocal<FieldsRun?>()

internal actual var fieldsRun: FieldsRun?
    get() = runOfFields.get()
    set(value) = runOfFields.set(value)

@Suppress("NOTHING_TO_INLINE")
internal actual inline fun InstalledSink.addWithoutRoom() {
    try {
        synchronized(withoutRoom) { failedWithoutRoom += 1 }
    } catch (_: Throwable) {
        // From JDK 22 on, a thread's first full stack may have no room even to enter the monitor.
        failedWithoutLock += 1
    }
}

@Suppress("NOTHING_TO_INLINE")
internal actual inline fun InstalledSink.addedWithoutRoom(): Int =
    synchronized(withoutRoom) { failedWithoutRoom } + failedWithoutLock
