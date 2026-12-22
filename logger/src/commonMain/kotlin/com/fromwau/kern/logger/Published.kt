@file:OptIn(ExperimentalAtomicApi::class, ExperimentalForInheritanceCoroutinesApi::class)

package com.fromwau.kern.logger

import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.minusAssign
import kotlin.concurrent.atomics.plusAssign
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalForInheritanceCoroutinesApi
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * A value of the logger's that anyone may collect, safe to change under a lock: a collector resumed in place is code
 * of the app's, which may block or call the logger, so it is resumed on a thread of its own in [scope] and never on the
 * one that changes the value.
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
    private class Version<out T>(val number: Long, val value: T)

    private val newest = AtomicReference(Version(0, initial))
    private val shown = MutableStateFlow(newest.load())
    private val collectors = AtomicInt(0)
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
        // With nobody collecting this costs no more than the change.
        if (collectors.load() > 0) showing.ask()
    }

    override suspend fun collect(collector: FlowCollector<T>): Nothing {
        // Counted first, so a change is either in what is read here or shown later.
        collectors += 1
        try {
            var last = newest.load()
            collector.emit(last.value)
            shown.collect { version ->
                if (version.number <= last.number) return@collect
                val isNew = version.value != last.value
                last = version
                if (isNew) collector.emit(version.value)
            }
        } finally {
            collectors -= 1
        }
    }

    /** Shows the newest of [values] to their collectors, one round at a time, which keeps them in order. */
    private class Showing(private val scope: CoroutineScope) {
        val values = mutableListOf<Published<*>>()
        private val asked = AtomicInt(0)

        fun ask() {
            if (asked.fetchAndAdd(1) > 0) return
            val _ = scope.launch(sinkDispatcher()) {
                do {
                    val answered = asked.load()
                    // Read last to first, so what a later one builds on is in what is read of the earlier ones.
                    values.asReversed().map { it.newestToShow() }.asReversed().forEach { show -> show() }
                } while (asked.addAndFetch(-answered) > 0)
            }
        }
    }

    private fun newestToShow(): () -> Unit {
        val version = newest.load()
        return { shown.value = version }
    }
}
