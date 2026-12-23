package com.fromwau.kern.logger

import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.test.support.DROPPED_FRAME_ARGS
import com.fromwau.kern.test.support.DroppedFrames
import com.fromwau.kern.test.support.becomesTrue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

private const val FINE = "fine"
private const val NOTHING_ENDED = "nothing ended"

/**
 * Ends one method of a logger that is in full use as [DroppedFrames] does, at the place the first argument names,
 * and prints what then no longer works.
 */
internal object DroppedLoggerFrameProgram {
    /** All that `Dispatchers.IO` has. */
    private const val SHARED_THREADS = 64

    private const val SHARED = "shared"

    private class Counting : LogSink {
        override val name = "counting"
        override val onFailure = SinkFailure.Drop(Duration.ZERO)

        @Volatile
        var written = 0L

        /** The lines of [linesFromSharedThreads], without the logger's own on what it dropped before. */
        @Volatile
        var shared = 0

        @Volatile
        var last: LogEntry? = null

        override fun write(entry: LogEntry, config: SinkConfig): EmptyResult<SinkError> {
            if (place == "write") DroppedFrames.trap(entry)
            written++
            if (entry.message == SHARED) shared++
            last = entry
            return done
        }
    }

    private val done = Ok(Unit)
    private var place = ""

    /** How many of the threads the worker shares with the app's own coroutines get a line to [sink]. */
    private fun linesFromSharedThreads(log: TaggedLogger, sink: Counting, logger: Logger): Int {
        val together = CountDownLatch(SHARED_THREADS)
        runBlocking {
            repeat(SHARED_THREADS) {
                launch(Dispatchers.IO) {
                    together.countDown()
                    val _ = together.await(5, TimeUnit.SECONDS)
                    log.i { SHARED }
                }
            }
        }
        val _ = logger.flush(5.seconds)
        return sink.shared
    }

    @JvmStatic
    fun main(args: Array<String>) {
        place = args.single()
        val sink = Counting()
        val logger = Logger()
        logger.report = {}
        logger.configure { LoggerConfig(listOf(ConfiguredSink(sink))) }.assertSuccess()
        val step = Logger.Step.entries.firstOrNull { it.name == place }
        if (step != null) logger.failAt = { if (it === step) DroppedFrames.trap(it) }
        val installed = logger.sinks.value.single()
        val fields = mapOf("a" to 1)
        val log = logger.tag("app").fields {
            if (place == "fields") DroppedFrames.trap(fields)
            putAll(fields)
        }
        repeat(3) {
            repeat(200_000) {
                log.i { "warm" }
                // So that waking the worker is compiled as well.
                if (it % 10 == 0) while (!installed.isAsleep) Thread.onSpinWait()
            }
            // The JIT compiles beside this.
            Thread.sleep(300)
        }
        val _ = logger.flush(10.seconds)
        val _ = DroppedFrames.endOne { log.i { "ends" } }

        val wrong = mutableListOf<String>()
        if (!DroppedFrames.hasEnded) return println(NOTHING_ENDED).also { exitProcess(0) }
        val before = sink.written
        log.i { "after" }
        if (!runBlocking { becomesTrue(5.seconds) { sink.written > before } }) wrong += "not written by itself"
        val flushed = logger.flush(5.seconds)
        if (flushed != Ok(Flushed.FullyWritten) && sink.last?.message != "after") wrong += "flush: $flushed"
        log.i { "last" }
        val _ = logger.flush(5.seconds)
        if (sink.last?.message != "last") wrong += "last line not written"
        if (sink.last?.fields != fields) wrong += "fields: ${sink.last?.fields}"
        if (linesFromSharedThreads(log, sink, logger) != SHARED_THREADS) wrong += "a thread no longer logs to the sink"
        logger.configure { LoggerConfig(emptyList()) }.assertSuccess()
        if (!runBlocking { becomesTrue(8.seconds) { logger.draining.value.isEmpty() } }) wrong += "never drained"
        println(if (wrong.isEmpty()) FINE else "$place: $wrong")
        exitProcess(0)
    }
}

class DroppedFrameJvmTest {
    // Where the JIT left nothing out, no method ends, which says nothing about the logger.
    private fun assertGoesOn(places: List<String>) {
        val programs = places.map { listOf(DroppedLoggerFrameProgram::class.java.name, it) }

        val outputs = outputsOf(
            programs,
            heap = "64m",
            limit = 90.seconds,
            withStandardError = false,
            jvmArgs = DROPPED_FRAME_ARGS,
        ).map { it?.trim() }

        assertEquals(emptyList(), outputs.filterNot { it == FINE || it == NOTHING_ENDED })
        assertTrue(FINE in outputs, "no method ended at any of $places")
    }

    @Test
    fun `the logger goes on after a full heap ended a log call without its finally`() =
        assertGoesOn(listOf("fields", "OFFERING", "QUEUED", "LEAVING", "WAKING", "WOKEN"))

    @Test
    fun `the logger goes on after a full heap ended a write of its worker without its finally`() =
        assertGoesOn(listOf("write", "write", "WROTE", "TAKEN"))
}
