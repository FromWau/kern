@file:OptIn(ExperimentalAtomicApi::class)

package com.fromwau.kern.logger

import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertSuccess
import java.util.Random
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.thread
import kotlin.system.exitProcess
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** A program that logs from three threads on a full heap, lets go of it, and says whether its sink still writes. */
internal object FullHeapProgram {
    private const val MILLIS = 3_000L

    private val isWritten = AtomicBoolean(false)

    private fun take(entry: LogEntry): EmptyResult<SinkError> {
        if (entry.message == "after") isWritten.store(true)
        return Ok(Unit)
    }

    private val sinks = mapOf(
        "plain" to LogSink("plain", onFailure = SinkFailure.Drop(backoff = Duration.ZERO)) { entry, _ -> take(entry) },
        "suspending" to SuspendingSink(
            "suspending",
            onFailure = SinkFailure.Drop(backoff = Duration.ZERO),
        ) { entries, _ ->
            entries.forEach { val _ = take(it) }
            Ok(Unit)
        },
    )

    /** Fills the heap to the last bytes and frees a little, a different amount each time, so [log] fails anywhere. */
    private fun fill(until: Long, log: () -> Unit) {
        val held = arrayOfNulls<ByteArray>(60_000)
        val random = Random()
        var size = 0
        while (System.nanoTime() < until) {
            for (bytes in intArrayOf(65_536, 4_096, 256)) {
                try {
                    while (size < held.size) {
                        held[size] = ByteArray(bytes)
                        size++
                    }
                } catch (_: OutOfMemoryError) {
                }
            }
            repeat(20) {
                repeat(random.nextInt(12)) { if (size > 0) held[--size] = null }
                try {
                    log()
                } catch (_: OutOfMemoryError) {
                    // From the arguments of the call, which the logger cannot catch.
                }
            }
        }
    }

    @JvmStatic
    fun main(args: Array<String>) {
        Log.configure { LoggerConfig(listOf(ConfiguredSink(sinks.getValue(args.single())))) }.assertSuccess()
        val log = Log.tag("app")
        log.i { "before" }
        val _ = Log.flush(5.seconds)

        // What the last line needs is loaded here: a class that fails to load on the full heap fails for good.
        println("started")

        val until = System.nanoTime() + MILLIS * 1_000_000
        // None fills the heap before the last has started, which takes memory on this thread.
        val haveStarted = CountDownLatch(1)
        val threads = List(3) {
            thread {
                try {
                    haveStarted.await()
                    fill(until) { log.i("a" to 1) { "full" } }
                } catch (_: OutOfMemoryError) {
                }
            }
        }
        haveStarted.countDown()
        threads.forEach { it.join() }
        System.gc()

        log.i { "after" }
        val flushed = Log.flush(5.seconds)
        println(if (isWritten.load()) "fine" else "silent: $flushed")
        exitProcess(0)
    }
}

class FullHeapJvmTest {
    @Test
    fun `a flush after a full heap brings every sink back`() {
        val programs = List(PROCESSES) { number ->
            listOf(FullHeapProgram::class.java.name, if (number % 2 == 0) "plain" else "suspending")
        }

        val ends = outputsOf(programs, heap = "64m", limit = 60.seconds).map { output ->
            // The JDK may add lines of its own, about its classes that failed on the full heap.
            if (output == null) DID_NOT_END else if ("fine\n" in output) "fine" else output.takeLast(3_000)
        }

        assertEquals(List(PROCESSES) { "fine" }, ends)
    }

    private companion object {
        const val PROCESSES = 6
    }
}
