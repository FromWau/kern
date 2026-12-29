package com.fromwau.kern.logger

import kotlin.concurrent.Volatile
import kotlin.time.Duration
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * The sinks that changes of a logger's config removed, until no call into them can run any more. It sees that each
 * gets the entries of the log calls still under way and then ends.
 *
 * @param lock the logger's. It guards the list, and no code of the app's runs under it.
 * @param noteBehind is told that one of them lacks a task that could not be started, for [catchUp] to be called.
 */
internal class RemovedSinks(
    private val lock: Lock,
    private val scope: CoroutineScope,
    private val noteBehind: () -> Unit,
) {
    // Removed sinks that may still call their sink, or hold lines at Node.js, oldest removal first.
    private var retiring = emptyList<InstalledSink>()

    /** Those that may still call their sink, oldest removal first, and any that is over since [forgetOver]. */
    val all: List<InstalledSink>
        get() = lock.withLock { retiring }

    /** Takes in [removed]. Changes nothing where it throws. */
    fun add(removed: List<InstalledSink>) = lock.withLock { retiring = retiring.filterNot { it.isOver } + removed }

    /** Whether a handle removed before may still call [sink], which allows only one call at a time. */
    fun isInUse(sink: LogSink): Boolean = lock.withLock { retiring.any { it.sink === sink && !it.isOver } }

    /** Lets go of those that are over. */
    fun forgetOver() = lock.withLock { retiring = retiring.filterNot { it.isOver } }

    /** Starts the tasks there was no room for. Returns whether one still lacks its own. */
    fun catchUp(): Boolean {
        val behind = all.filter { it.runner.isBehind }
        behind.forEach { it.runner.catchUp() }
        return behind.any { it.runner.isBehind }
    }

    /** Has the config that [change] replaced end, and its removed sinks with it. False where there is no room. */
    fun retire(change: Change): Boolean {
        if (change.isRetired) return true
        orWithoutRoom(
            call = {
                val replaced = change.replaced
                change.removed.forEach { it.markRemoved() }
                replaced.retire(change.endBy) {
                    change.removed.forEach { it.remove(change.removedAt) }
                    if (change.removed.any { it.runner.isBehind }) noteBehind()
                }
                replaced.finish()
                if (replaced.isFirstOfWaiting || replaced.isUnfinished) endLater(replaced)
                change.isRetired = !replaced.isUnfinished
            },
            failed = {},
        )
        return change.isRetired
    }

    /** That a config took the place of [replaced], and [removed] are the sinks it does not have. */
    class Change(
        val replaced: Delivery,
        val removed: List<InstalledSink>,
        retireTimeout: Duration,
    ) {
        val removedAt = TimeSource.Monotonic.markNow()
        val endBy = removedAt + (removed.minOfOrNull { it.terms.retireTimeout } ?: retireTimeout)

        /** Whether the end of [replaced] is certain. */
        @Volatile
        var isRetired = false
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
                    list.finish()
                    list = list.next
                }
            }
        } catch (_: Throwable) {
            first.end()
        }
    }
}
