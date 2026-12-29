package com.fromwau.kern.logger

private val marks = ThreadLocal<Array<Any?>>()

internal actual fun threadMarks(): Array<Any?> = marks.get() ?: arrayOfNulls<Any>(Mark.COUNT).also(marks::set)

internal actual fun threadMarksToSet(): Array<Any?> = threadMarks()
