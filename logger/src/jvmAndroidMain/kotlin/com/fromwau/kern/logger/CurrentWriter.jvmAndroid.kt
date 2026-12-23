package com.fromwau.kern.logger

private val writer = ThreadLocal<InstalledSink?>()

internal actual var currentWriter: InstalledSink?
    get() = writer.get()
    set(value) = writer.set(value)

private val runOfFields = ThreadLocal<FieldsRun?>()

internal actual var fieldsRun: FieldsRun?
    get() = runOfFields.get()
    set(value) = runOfFields.set(value)
