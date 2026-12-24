@file:OptIn(ExperimentalAtomicApi::class, ExperimentalForInheritanceCoroutinesApi::class)

package com.fromwau.kern.logger

import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.update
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

        // Whether a round was asked for and may never run, as starting it threw. The next one asked for starts it.
        private val isRoundLost = AtomicBoolean(false)

        fun ask() {
            // One step, or two that ask at once would both start it, and collectors miss the newest value.
            if (asked.fetchAndAdd(1) > 0 && !isRoundLost.compareAndSet(expectedValue = true, newValue = false)) return
            try {
                val _ = scope.launchWithRoom { show() }
            } catch (_: Throwable) {
                isRoundLost.store(true)
            }
        }

        private fun show() {
            do {
                val answered = asked.load()
                // Read last to first, so what a later one builds on is in what is read of the earlier ones.
                values.asReversed().map { it.newestToShow() }.asReversed().forEach { show -> show() }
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
        val version = newest.load()
        return { collectors.load().forEach { it.show(version) } }
    }
}
