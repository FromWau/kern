@file:OptIn(ExperimentalAtomicApi::class)

package com.fromwau.kern.logger

import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.time.Duration
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * Says what goes wrong in one logger, to its [LoggerConfig.onReport] or else on standard error, and each trouble of a
 * sink only once until the sink is over it. Never throws.
 *
 * @param quiet how long a sink must have dropped nothing before its next drop is reported again.
 * @param onReport what the config in force has.
 */
internal class Reporter(
    private val quiet: Duration,
    private val onReport: () -> ((LoggerReport) -> Unit)?,
) {
    /** Where the lines go that no onReport takes. */
    val lines = AtomicReference<(String) -> Unit>(::reportToStandardError)

    // Guards the names below: those whose failure was reported and that have not written since, and those whose drop or
    // rejected call was reported, with when they last had one.
    private val lock = Lock()
    private val failing = mutableSetOf<String>()
    private val dropping = mutableMapOf<String, TimeMark>()
    private val rejecting = mutableMapOf<String, TimeMark>()

    // How many names all three hold, so that a write takes no lock where there are none.
    private val open = AtomicInt(0)

    /** Whether no failure of [name] was reported since it last wrote. Now one counts as reported. */
    fun isFirstFailure(name: String): Boolean = lock.withLock { failing.add(name).also { countOpen() } }

    /** Whether no drop of [name] was reported since it last wrote without one for long enough. Now one counts so. */
    fun isFirstDrop(name: String): Boolean = isFirst(dropping, name)

    /** Counts the quiet time of [name] anew from now, where a drop of it was reported. */
    fun dropsOn(name: String) = lock.withLock {
        if (name in dropping) dropping[name] = TimeSource.Monotonic.markNow()
    }

    /** [isFirstDrop] for a call that the sink rejected, which no other drop of that name keeps unsaid. */
    fun isFirstRejection(name: String): Boolean = isFirst(rejecting, name)

    private fun isFirst(reported: MutableMap<String, TimeMark>, name: String): Boolean = lock.withLock {
        val isFirst = reported.put(name, TimeSource.Monotonic.markNow()) == null
        countOpen()
        isFirst
    }

    /** Lets the next failure of [name] be reported again, and its next drop once it has dropped none for long. */
    fun wrote(name: String) {
        if (open.load() == 0) return
        lock.withLock {
            val _ = failing.remove(name)
            forgetIfQuiet(dropping, name)
            forgetIfQuiet(rejecting, name)
            countOpen()
        }
    }

    /** Forgets what was reported under every name but [names]. */
    fun forgetAllBut(names: Set<String>) {
        if (open.load() == 0) return
        lock.withLock {
            val _ = failing.retainAll(names)
            val _ = dropping.keys.retainAll(names)
            val _ = rejecting.keys.retainAll(names)
            countOpen()
        }
    }

    // Both under lock.

    private fun countOpen() = open.store(failing.size + dropping.size + rejecting.size)

    private fun forgetIfQuiet(reported: MutableMap<String, TimeMark>, name: String) {
        val last = reported[name] ?: return
        if (last.elapsedNow() < quiet) return
        val _ = reported.remove(name)
    }

    /** Reports that the sink [name] lost entries. */
    fun lost(name: String, loss: LossReport) =
        report("sink \"$name\" ${loss.says}") { LoggerReport.EntriesLost(name, loss.loss, it) }

    /**
     * Gives [onReport] what [typed] makes of [message], or writes [message] to standard error where there is none,
     * where [typed] fails, and for what the app's own [onReport] causes, which could go on for ever.
     */
    fun report(message: String, typed: (text: String) -> LoggerReport) {
        val onReport = onReport().takeUnless { isReporting } ?: return write(message)
        val report = try {
            typed(failureLines("$INTERNAL_TAG: $message"))
        } catch (_: Throwable) {
            return write(message)
        }
        isReporting = true
        try {
            onReport(report)
        } catch (e: Throwable) {
            keepInterrupt(e)
            write(message)
            write("onReport threw\n${e.stackTraceOrPlaceholder()}")
        } finally {
            isReporting = false
        }
    }

    private fun write(message: String) {
        try {
            lines.load()("$INTERNAL_TAG: $message")
        } catch (_: Throwable) {
            // Standard error failing loses this one report, and the logger goes on: there is nowhere left to report it.
        }
    }
}
