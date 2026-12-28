@file:OptIn(InternalKernApi::class)

package com.fromwau.kern.logger

import com.fromwau.kern.terminal.Stream
import com.fromwau.kern.text.InternalKernApi
import kotlin.time.Duration
import kotlin.time.TimeMark
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.Job

/**
 * The lines of one sink that Node.js took for its streams. It writes them later and answers for each stream's in their
 * order. No other platform has any, as a line has left the program there once it is written. For one thread only.
 */
internal class NodeLines {
    private val byStream = mutableMapOf<Stream, OfStream>()

    /** How many lines Node.js has not answered for yet. */
    val held: Int
        get() = byStream.values.sumOf { it.held }

    fun of(stream: Stream): OfStream = byStream.getOrPut(stream) { OfStream() }

    /** Waits for every line taken so far. Each to be followed by [Wait.end]. */
    fun beginWaits(): List<Wait> = byStream.values.map { it.beginWait() }

    class OfStream {
        private var taken = 0L
        private var answered = 0L
        private val waits = mutableListOf<StreamWait>()

        val held: Int
            get() = (taken - answered).toInt()

        fun take() {
            taken++
        }

        fun answer() {
            answered++
            // A copy, as whoever waits may go on in place and end its wait.
            waits.filter { it.left == 0 }.forEach { val _ = it.over.complete() }
        }

        fun beginWait(): Wait = StreamWait(target = taken).also {
            waits += it
            if (it.left == 0) {
                val _ = it.over.complete()
            }
        }

        private inner class StreamWait(private val target: Long) : Wait {
            override val over: CompletableJob = Job()
            override val left: Int
                get() = (target - answered).coerceAtLeast(0).toInt()

            override fun end() {
                waits -= this
            }
        }
    }

    interface Wait {
        val over: Job

        /** How many of the lines waited for Node.js has not answered for yet. */
        val left: Int

        fun end()
    }
}

/**
 * Waits until [limit] for Node.js to write the lines of [sinks] it holds now. Returns how many it still holds of each
 * sink, only those with any. A limit that has passed still gives it one turn, to answer for what is written.
 */
internal suspend fun awaitNode(sinks: List<InstalledSink>, limit: TimeMark): Map<InstalledSink, Int> {
    val waits = sinks.filter { it.heldByNode > 0 }.associateWith { it.beginNodeWaits() }
    if (waits.isEmpty()) return emptyMap()
    val all = waits.values.flatten()
    try {
        withinLimit((-limit.elapsedNow()).coerceAtLeast(Duration.ZERO)) { all.forEach { it.over.join() } }
        return waits.mapValues { (val each = value) -> each.sumOf { it.left } }.filterValues { it > 0 }
    } finally {
        all.forEach { it.end() }
    }
}
