package com.fromwau.kern.logger

import kotlin.native.concurrent.ThreadLocal

@ThreadLocal
internal actual var currentWriter: InstalledSink? = null

@ThreadLocal
internal actual var isReporting: Boolean = false

@ThreadLocal
internal actual var fieldsRun: FieldsRun? = null

@Suppress("NOTHING_TO_INLINE")
internal actual inline fun InstalledSink.addWithoutRoom() {
    failedWithoutRoom += 1
}

@Suppress("NOTHING_TO_INLINE")
internal actual inline fun InstalledSink.addedWithoutRoom(): Int = failedWithoutRoom
