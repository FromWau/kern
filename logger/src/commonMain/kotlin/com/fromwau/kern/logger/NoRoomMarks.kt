package com.fromwau.kern.logger

import kotlin.jvm.JvmField

/**
 * Marks in [marks], at the place of [severity], that a log call had no room. Each logger has such an array, and its
 * numbers say only whether something changed: two threads that raise one at the same moment may raise it by one. None
 * is ever set back.
 */
// No call, no loop and no object, as on JS any of them may throw on so full a stack, and so may a look at a property of
// an object from another file. Written out, as ++ takes a variable more, which makes the frame of every log function
// larger.
@Suppress("NOTHING_TO_INLINE", "ReplaceWithOperatorAssignment")
internal inline fun raise(marks: IntArray, severity: Int) {
    marks[severity] = marks[severity] + 1
}

/** The severity of [level], one of all [levels], found without a call: on JS reading it is one. */
// Without a loop, as for raise.
@Suppress("NOTHING_TO_INLINE")
internal inline fun severityIn(levels: Array<LogLevel>, level: LogLevel): Int = when {
    level === levels[Severity.VERBOSE] -> Severity.VERBOSE
    level === levels[Severity.DEBUG] -> Severity.DEBUG
    level === levels[Severity.INFO] -> Severity.INFO
    level === levels[Severity.WARN] -> Severity.WARN
    level === levels[Severity.ERROR] -> Severity.ERROR
    level === levels[Severity.WTF] -> Severity.WTF
    else -> Severity.OFF
}

/**
 * What one sink looks at to see whether log calls on their way to it had no room. Guarded by the sink's lock, but for
 * the numbers themselves.
 *
 * @param byLevel the marks of the sink's logger. One is of a level alone, so a sink that takes that for other tags
 *   only, or that got the entry before the call ran out of room, sees it too.
 * @param atQueue one number: the calls that had no room once this sink's own queue was to take the entry.
 * @param leastSevere the least severe level the sink takes for any tag.
 */
internal class NoRoomMarks(
    private val byLevel: IntArray,
    private val atQueue: IntArray,
    @JvmField var leastSevere: Int,
) {
    // What each came to at the last look that found it raised.
    private val seen = byLevel.copyOf()
    private var seenAtQueue = atQueue[0]

    /**
     * Runs [note] for each number raised since the last look. One at a level the sink does not take stays as it is for
     * a look once the sink does, as a log call may have seen the new level first.
     */
    inline fun look(note: () -> Unit) {
        val calls = atQueue[0]
        if (calls != seenAtQueue) {
            note()
            seenAtQueue = calls
        }
        for (severity in leastSevere..<Severity.OFF) {
            val raised = byLevel[severity]
            if (raised != seen[severity]) {
                note()
                seen[severity] = raised
            }
        }
    }
}
