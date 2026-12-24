package com.fromwau.kern.logger

import kotlin.native.concurrent.ThreadLocal

@ThreadLocal
internal actual var currentWriter: InstalledSink? = null

@ThreadLocal
internal actual var isReporting: Boolean = false

@ThreadLocal
internal actual var fieldsRun: FieldsRun? = null

internal actual inline fun <T> aloneWithoutCall(guard: Any, block: () -> T): T = block()
