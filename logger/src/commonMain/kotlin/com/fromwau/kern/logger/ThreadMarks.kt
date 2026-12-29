package com.fromwau.kern.logger

/**
 * What the calling thread is in the middle of: one element for each constant of [Mark], null or false where it is not.
 * An array of the thread's own, as the element is set back where the stack may have no room for a call. Setting a
 * property is one on JS, and setting a thread local on the JVM. Of any type, so that no thread keeps a class of the
 * logger, and all it was loaded with, once it logs no more.
 */
internal expect fun threadMarks(): Array<Any?>

/**
 * [threadMarks] for a caller that sets one. On Wasm a full stack ends functions without their `finally`: a mark that is
 * left set then is cleared as soon as the program's code has returned to its host.
 */
internal expect fun threadMarksToSet(): Array<Any?>

// Numbers, as reading the entry of an enum is a call on JS, for which a full stack has no room.
internal object Mark {
    /** The sink whose write is running on this thread, so an entry it logs is not sent back to it. */
    const val WRITER = 0

    /**
     * The sink whose runner this thread runs a step of, a call into the sink or anything around it: a flush or close
     * asked for here would wait for that step, and is refused.
     */
    const val STEPPING = 1

    /** Whether this thread runs an app's [LoggerConfig.onReport]. */
    const val REPORTING = 2

    /** The innermost run of a [TaggedLogger.fields] block on this thread. */
    const val FIELDS = 3

    const val COUNT = 4
}

/** Runs [block] with the [mark] of this thread set to [value], and then sets it back whatever happened. */
internal inline fun <T> marked(mark: Int, value: Any, block: () -> T): T {
    val marks = threadMarksToSet()
    val before = marks[mark]
    marks[mark] = value
    try {
        return block()
    } finally {
        marks[mark] = before
    }
}

internal val currentWriter: InstalledSink?
    get() = threadMarks()[Mark.WRITER] as InstalledSink?

internal val steppingSink: InstalledSink?
    get() = threadMarks()[Mark.STEPPING] as InstalledSink?

internal val isReporting: Boolean
    get() = threadMarks()[Mark.REPORTING] == true

internal val fieldsRun: FieldsRun?
    get() = threadMarks()[Mark.FIELDS] as FieldsRun?
