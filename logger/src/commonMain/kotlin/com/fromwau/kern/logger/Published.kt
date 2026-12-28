@file:OptIn(ExperimentalAtomicApi::class, ExperimentalForInheritanceCoroutinesApi::class)

package com.fromwau.kern.logger

import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.update
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalForInheritanceCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.StateFlow

/**
 * A value of the logger's that anyone may collect, safe to change under a lock: a collector resumed in place is code
 * of the app's, which may block or call the logger, so it is resumed on a thread of its own in [scope] and never on the
 * one that changes the value.
 *
 * [StateFlow] is not meant to be implemented outside kotlinx.coroutines, so an update of it may add members to
 * implement here.
 *
 * [value] is the newest at once, and so is what a new collector starts with. Later values reach a collector a moment
 * after they are set, in order, with those in between left out if it is slow.
 *
 * @param behind a value whose earlier changes reach its collectors before a later change of this reaches any. In
 *   return a collector that blocks holds up those of both.
 */
internal class Published<T>(
    initial: T,
    scope: CoroutineScope,
    behind: Published<*>? = null,
) : StateFlow<T> {
    // Told apart by number, so no equals of the app's runs while a value changes.
    internal class Version<out T>(val number: Long, val value: T)

    private val newest = AtomicReference(Version(0, initial))

    // What each collector is shown and has not collected yet, the newest alone. One of its own for each, so that one
    // whose dispatcher throws as it is resumed does not touch the others.
    private val collectors = AtomicReference<List<Mailbox<Version<T>>>>(emptyList())
    private val showing: Showing = behind?.showing ?: Showing(scope)

    /** Runs as a round reads the newest value, so a test can fail it there as a full heap does. */
    internal var beforeShown: (() -> Unit)? = null

    init {
        showing.values += this
    }

    override var value: T
        get() = newest.load().value
        set(value) = update { value }

    override val replayCache: List<T>
        get() = listOf(value)

    /** Sets the value to what [change] makes of the current one; [change] may run more than once. */
    fun update(change: (T) -> T) {
        while (true) {
            val before = newest.load()
            if (newest.compareAndSet(before, Version(before.number + 1, change(before.value)))) break
        }
        showNewest()
    }

    /** What [publish] makes [value] the newest with. Nothing else may change the value in between. */
    fun prepare(value: T): Version<T> = Version(newest.load().number + 1, value)

    /** Takes no memory and never throws, so that several changes can be made as one, or none of them. */
    fun publish(prepared: Version<T>) {
        newest.store(prepared)
        showNewest()
    }

    private fun showNewest() {
        // With nobody collecting this costs no more than the change.
        if (collectors.load().isNotEmpty()) showing.ask()
    }

    override suspend fun collect(collector: FlowCollector<T>): Nothing {
        val shown = Mailbox<Version<T>>()
        // Listed first, so a change is either in what is read here or shown later.
        collectors.update { it + shown }
        try {
            var last = newest.load()
            collector.emit(last.value)
            while (true) {
                val version = shown.take()
                // Taking a value already there does not look for a cancellation.
                currentCoroutineContext().ensureActive()
                if (version.number <= last.number) continue
                val isNew = version.value != last.value
                last = version
                if (isNew) collector.emit(version.value)
            }
        } finally {
            collectors.update { it - shown }
        }
        awaitCancellation()
    }

    /** Shows the newest of [values] to their collectors, one round at a time, which keeps them in order. */
    private class Showing(private val scope: CoroutineScope) {
        val values = mutableListOf<Published<*>>()
        private val asked = AtomicInt(0)

        /** Since when a launched task has not begun, and so will show what is the newest by then; null for none. */
        private val startingSince = AtomicReference<TimeMark?>(null)

        // After this long a task that has not begun counts as lost. Not in the file, whose initializer would first run
        // in a change, on what may be a full stack.
        private val longestStart = 1.seconds

        /**
         * One task at a time, as a value may change with every log call. Where one cannot start, what changed until then
         * is shown with the next change, and where one was lost, with the next after [longestStart].
         */
        fun ask() {
            try {
                if (joinRound()) return
                val since = startingSince.load()
                // A full heap can end a task before it begins. Two at once do no harm, as only one of them shows.
                if (since != null && since.elapsedNow() < longestStart) return
                // First, as a full stack may have no room to take the claim back.
                requireStackRoom()
                val now: TimeMark = TimeSource.Monotonic.markNow()
                if (startingSince.compareAndSet(since, now)) start()
            } catch (_: Throwable) {
            }
        }

        /**
         * Has the round under way go round again; false where there is none. Only a task begins one: a count left at
         * one by a caller whose stack is full would end every later round.
         */
        private fun joinRound(): Boolean {
            while (true) {
                val before = asked.load()
                if (before == 0) return false
                if (asked.compareAndSet(before, before + 1)) return true
            }
        }

        private fun start() {
            try {
                val _ = scope.launchWithRoom {
                    // Cleared first, so what changes from here on joins the round or starts the next task.
                    startingSince.store(null)
                    show()
                }
            } catch (e: Throwable) {
                startingSince.store(null)
                throw e
            }
        }

        private fun show() {
            // The round under way goes round again for this one.
            if (asked.fetchAndAdd(1) > 0) return
            do {
                val answered = asked.load()
                try {
                    // Read last to first, so what a later one builds on is in what is read of the earlier ones.
                    values.asReversed().map { it.newestToShow() }.asReversed().forEach { show -> show() }
                } catch (_: Throwable) {
                    // A full heap. Thrown on, it would leave the count above zero, and no later round would begin.
                }
            } while (asked.addAndFetch(-answered) > 0)
        }
    }

    private fun Mailbox<Version<T>>.show(version: Version<T>) {
        try {
            put(version)
        } catch (_: Throwable) {
            // The dispatcher of a collector would not resume it, which loses that collector alone.
        }
    }

    private fun newestToShow(): () -> Unit {
        beforeShown?.invoke()
        val version = newest.load()
        return { collectors.load().forEach { it.show(version) } }
    }
}
