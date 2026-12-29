package com.fromwau.kern.logger

// Properties of the object itself, as reading or setting one of Kotlin's is a call.
internal actual class Sent actual constructor(actual val writer: InstalledSink?) {
    actual inline var next: Int
        get() = asDynamic().sentNext
        set(value) {
            asDynamic().sentNext = value
        }

    actual inline var firstTaker: Int
        get() = asDynamic().sentFirstTaker
        set(value) {
            asDynamic().sentFirstTaker = value
        }

    actual inline var cells: IntArray?
        get() = asDynamic().sentCells
        set(value) {
            asDynamic().sentCells = value
        }

    actual inline var row: Int
        get() = asDynamic().sentRow
        set(value) {
            asDynamic().sentRow = value
        }

    actual inline var waking: SinkRunner?
        get() = asDynamic().sentWaking
        set(value) {
            asDynamic().sentWaking = value
        }

    init {
        next = 0
        firstTaker = SENT_TO_ALL
        cells = null
        row = 0
        waking = null
    }
}
