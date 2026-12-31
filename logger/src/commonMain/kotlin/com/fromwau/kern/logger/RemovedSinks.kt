package com.fromwau.kern.logger

import kotlin.concurrent.Volatile
import kotlin.jvm.JvmField
import kotlin.time.Duration
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * The sinks that changes of a logger's config removed, until no call into them can run any more. It sees that each
 * gets the entries of the log calls still under way and then ends.
 *
 * @param lock the logger's. It guards the list, and no code of the app's runs under it.
 * @param behind notes that something found no room, for [catchUp] to be called.
 */
internal class RemovedSinks(
    private val lock: Lock,
    private val scope: CoroutineScope,
    private val behind: Behind,
) {
    // Removed sinks that may still call their sink, or hold lines at Node.js, oldest removal first.
    private var retiring = emptyList<InstalledSink>()

    // The changes whose removed sinks were not all told of it yet, as a log call may still send to them, oldest first.
    private var changes = emptyList<Change>()

    /** Those that may still call their sink, oldest removal first, and any that is over since [forgetOver]. */
    val all: List<InstalledSink>
        get() = lock.withLock { retiring }

    /** Whether one of them found no room for something, such as a worker that died and that no log call wakes again. */
    val isAnyBehind: Boolean
        get() = all.any { it.runner.isBehind }

    /** Takes in [change], for [retire] to be called next. Changes nothing where it throws. */
    fun add(change: Change) = lock.withLock {
        val following = changes.filterNot { it.isDone } + change
        retiring = retiring.filterNot { it.isOver } + change.removed
        changes = following
    }

    /** Whether a handle removed before may still call [sink], which allows only one call at a time. */
    fun isInUse(sink: LogSink): Boolean = lock.withLock { retiring.any { it.sink === sink && !it.isOver } }

    /** Lets go of those that are over. */
    fun forgetOver() = lock.withLock { retiring = retiring.filterNot { it.isOver } }

    /** Does all again that may have found no room. */
    fun catchUp() {
        lock.withLock { changes.filterNot { it.isDone }.also { changes = it } }.forEach(::retire)
        all.forEach { sink ->
            if (sink.runner.isBehind) {
                sink.runner.catchUp()
                if (sink.runner.isBehind) behind.isAny = true
            }
        }
    }

    /** Has the config that [change] replaced end, and its removed sinks with it. To do it again changes nothing. */
    fun retire(change: Change) = orWithoutRoom(
        call = {
            val replaced = change.replaced
            change.removed.forEach { it.markRemoved() }
            // One that has ended runs this no more, and may have had no room for it then.
            if (replaced.ended.isCompleted) endSinksOf(change) else replaced.retire(change.endBy) { endSinksOf(change) }
            if (replaced.isFirstOfWaiting) endLater(replaced)
        },
        failed = { behind.isAny = true },
    )

    private fun endSinksOf(change: Change) = orWithoutRoom(
        call = {
            change.removed.forEach {
                it.remove(change.removedAt)
                if (it.runner.isBehind) behind.isAny = true
            }
        },
        failed = { behind.isAny = true },
    )

    /** That a config took the place of [replaced], and [removed] are the sinks it does not have. */
    class Change(
        val replaced: Delivery,
        val removed: List<InstalledSink>,
        retireTimeout: Duration,
    ) {
        val removedAt = TimeSource.Monotonic.markNow()
        val endBy = removedAt + (removed.minOfOrNull { it.terms.retireTimeout } ?: retireTimeout)

        /** Whether [replaced] has ended and each of [removed] knows of its removal. */
        val isDone: Boolean
            get() = replaced.ended.isCompleted && removed.all { it.runner.isRemoved }
    }

    /**
     * Ends [first] and those that wait for it in time, though a log call that sends through one stands still, or ended
     * without leaving it. One task for all of them, as thousands may wait for one call.
     */
    private fun endLater(first: Delivery) {
        try {
            // Not on the scope's own dispatcher, whose thread the reports need.
            val _ = scope.launch(sinkDispatcher()) {
                var list: Delivery? = first
                while (list != null) {
                    val by = list.endBy ?: return@launch
                    waitInTask(list.ended, by)
                    list.end()
                    list = list.next
                }
            }
        } catch (_: Throwable) {
            first.end()
        }
    }
}

/**
 * Whether something that a change of a logger's config or the removal of a sink asks for may have found no room, until
 * all of it is done again. A field that others write directly, as there may be no room for a call.
 */
internal class Behind {
    @JvmField
    @Volatile
    var isAny = false
}
