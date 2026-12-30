package com.fromwau.kern.logger

import kotlin.native.concurrent.ThreadLocal

@ThreadLocal
private val marks = arrayOfNulls<Any>(Mark.COUNT)

internal actual fun threadMarks(): Array<Any?> = marks

internal actual fun threadMarksToSet(): Array<Any?> = marks
