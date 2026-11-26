package com.fromwau.kern.exec

/** Runs [block] with [signal] ignored in this whole process, then puts back the action it had. */
expect fun <T> withSignalIgnored(
    signal: Int,
    block: () -> T,
): T

/** Runs [block] with [signal] blocked on this thread, then puts back the thread's mask. */
expect fun <T> withSignalBlocked(
    signal: Int,
    block: () -> T,
): T

/** The mask on line [field] of `/proc/self/status` as `cat`, started directly, sees it. */
internal fun childSignals(field: String): Long {
    val status = Command(listOf("cat", "/proc/self/status")).events().text(ChildStream.Stdout)
    return status.signalMask(field)
}

/** The mask on line [field] of this `/proc/<pid>/status` text. */
internal fun String.signalMask(field: String): Long = lineSequence()
    .single { it.startsWith("$field:") }
    .substringAfter(':')
    .trim()
    .toLong(16)

/** Whether this `/proc/<pid>/status` signal mask holds [signal]. */
internal fun Long.has(signal: Int): Boolean = (this shr (signal - 1)) and 1L == 1L
