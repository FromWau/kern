package com.fromwau.kern.logger

import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.Job

/**
 * The lines of one sink that Node.js took for one of its streams. It writes them later and answers for each in their
 * order. No other platform has any, as a line has left the program there once it is written. For one thread only.
 */
internal class NodeLines {
    private var taken = 0L
    private var answered = 0L
    private val waits = mutableListOf<Wait>()

    /** How many lines Node.js has not answered for yet. */
    val held: Int
        get() = (taken - answered).toInt()

    fun take() {
        taken++
    }

    fun answer() {
        answered++
        if (waits.isEmpty()) return
        val now = TimeSource.Monotonic.markNow()
        waits.forEach { it.lastAnswer = now }
        // A copy, as whoever waits may go on in place and end its wait.
        waits.filter { it.left == 0 }.forEach { val _ = it.over.complete() }
    }

    /** Waits for every line taken so far. To be followed by [Wait.end]. */
    fun beginWait(): Wait = Wait(taken).also { waits += it }

    inner class Wait(private val target: Long) {
        val over: CompletableJob = Job()

        /** When Node.js last answered for a line, or when this wait began. */
        var lastAnswer: TimeMark = TimeSource.Monotonic.markNow()

        /** How many of the lines waited for Node.js has not answered for yet. */
        val left: Int
            get() = (target - answered).coerceAtLeast(0).toInt()

        fun end() {
            waits -= this
        }
    }
}

/**
 * Waits within [limit] for Node.js to write the lines of [sinks] it holds now; it is idle while it answers for none of
 * them. Returns how many it still holds of each sink, only those with any. A deadline that has passed still gives it
 * one turn, to answer for what is written.
 */
internal suspend fun awaitNode(sinks: List<InstalledSink>, limit: WaitLimit): Map<InstalledSink, Int> {
    val waits = sinks.filter { it.heldByNode > 0 }.associateWith { it.beginNodeWaits() }
    if (waits.isEmpty()) return emptyMap()
    try {
        val all = waits.values.flatten()
        do {
            withinLimit(limit.leftSince(all.lastAnswer())) {
                all.filter { it.left > 0 }.forEach { it.over.join() }
            }
        } while (all.any { it.left > 0 } && limit.leftSince(all.lastAnswer()).isPositive())
        return waits.mapValues { (val each = value) -> each.sumOf { it.left } }.filterValues { it > 0 }
    } finally {
        waits.values.flatten().forEach { it.end() }
    }
}

private fun List<NodeLines.Wait>.lastAnswer(): TimeMark =
    map { it.lastAnswer }.reduce { newest, next -> if (newest.isBefore(next)) next else newest }
