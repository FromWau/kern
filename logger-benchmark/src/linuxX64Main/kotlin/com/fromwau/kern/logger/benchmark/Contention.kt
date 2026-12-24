@file:OptIn(ExperimentalAtomicApi::class, ExperimentalForeignApi::class)

package com.fromwau.kern.logger.benchmark

import com.fromwau.kern.logger.ConfiguredSink
import com.fromwau.kern.logger.LogEntry
import com.fromwau.kern.logger.LogSink
import com.fromwau.kern.logger.Logger
import com.fromwau.kern.logger.LoggerConfig
import com.fromwau.kern.logger.SinkConfig
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.getOrElse
import kotlin.concurrent.atomics.AtomicLong
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.plusAssign
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.newSingleThreadContext
import kotlinx.coroutines.runBlocking
import platform.linux.RUSAGE_SELF
import platform.linux.getrusage
import platform.linux.rusage

private const val ENTRIES = 1_000_000
private const val ROUNDS = 5

/** What this process used of the processor so far, and how often its threads went to sleep by themselves. */
private class Used(val processor: Duration, val sleeps: Long)

private fun used(): Used = memScoped {
    val usage = alloc<rusage>()
    val _ = getrusage(RUSAGE_SELF, usage.ptr)
    val seconds = usage.ru_utime.tv_sec + usage.ru_stime.tv_sec
    val micros = usage.ru_utime.tv_usec + usage.ru_stime.tv_usec
    Used(seconds.seconds + micros.microseconds, usage.ru_nvcsw)
}

private class CountingSink : LogSink {
    val written = AtomicLong(0)

    override val name: String get() = "counting"

    override fun write(entry: LogEntry, config: SinkConfig) =
        Ok(Unit).also { written += 1 }
}

/**
 * What a log call costs without a JVM when 1, 4 and 16 threads log at once into a sink that does nothing. Look at the
 * share written too: a call that drops its entry is cheaper than one whose entry is written.
 */
@OptIn(DelicateCoroutinesApi::class, ExperimentalCoroutinesApi::class)
fun main() {
    for (count in listOf(1, 4, 16)) {
        val sink = CountingSink()
        val logger = Logger()
        logger.configure { LoggerConfig(listOf(ConfiguredSink(sink))) }.getOrElse { error("$it") }
        val log = logger.tag("bench")
        val threads = List(count) { newSingleThreadContext("bench $it") }
        repeat(ROUNDS) {
            val usedBefore = used()
            val writtenBefore = sink.written.load()
            val perThread = ENTRIES / count
            val spent = runBlocking {
                threads.map { thread ->
                    async(thread) {
                        val start = TimeSource.Monotonic.markNow()
                        repeat(perThread) { n -> log.i("job" to n, "worker" to 1) { "done" } }
                        start.elapsedNow()
                    }
                }.awaitAll()
            }
            // Fails for the entries dropped, which the share written shows.
            val _ = logger.flush()
            val usedAfter = used()
            val calls = perThread * count
            println(
                "$count threads: ${spent.sumOf { it.inWholeNanoseconds } / calls} ns a call, " +
                    "${(usedAfter.processor - usedBefore.processor).inWholeNanoseconds / calls} ns of processor, " +
                    "${(usedAfter.sleeps - usedBefore.sleeps) * 100 / calls} sleeps in 100 calls, " +
                    "${(sink.written.load() - writtenBefore) * 100 / calls} % written",
            )
        }
        threads.forEach { it.close() }
        val _ = logger.close()
    }
}
