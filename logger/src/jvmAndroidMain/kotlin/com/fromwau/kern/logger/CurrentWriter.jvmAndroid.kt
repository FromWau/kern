package com.fromwau.kern.logger

private val writer = ThreadLocal<InstalledSink?>()

internal actual var currentWriter: InstalledSink?
    get() = writer.get()
    set(value) = writer.set(value)

private val readingFields = ThreadLocal<Boolean?>()

internal actual var isReadingFields: Boolean
    get() = readingFields.get() == true
    set(value) = readingFields.set(value)
