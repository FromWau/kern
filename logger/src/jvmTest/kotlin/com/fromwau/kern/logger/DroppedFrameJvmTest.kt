@file:OptIn(ExperimentalAtomicApi::class)

package com.fromwau.kern.logger

import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.test.support.DROPPED_FRAME
import com.fromwau.kern.test.support.DROPPED_FRAME_ARGS
import com.fromwau.kern.test.support.DroppedFrames
import com.fromwau.kern.test.support.becomesTrue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.LockSupport
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.AtomicLong
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.minusAssign
import kotlin.concurrent.atomics.plusAssign
import kotlin.concurrent.thread
import kotlin.coroutines.CoroutineContext
import kotlin.system.exitProcess
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

private const val FINE = "fine"
private const val NOTHING_ENDED = "nothing ended"

/** Has the JIT make one method of more of a log call, so that more of the logger ends with it. */
private val DEEP_INLINING = listOf("-XX:MaxInlineLevel=40", "-XX:InlineSmallCode=20000", "-XX:MaxInlineSize=325")

/** How long to look for a program in which a method did end. One alone takes seconds, on a busy machine far longer. */
private val mostTime = 5.minutes

/** How long one program may take before it tells where it stands. */
private val programTime = 90.seconds

/**
 * Ends one method of a logger that is in full use as [DroppedFrames] does, at the place the first argument names,
 * and prints what then no longer works.
 */
internal object DroppedLoggerFrameProgram {
    /** All that `Dispatchers.IO` has. */
    private const val SHARED_THREADS = 64

    /** On three cores and JDK 17, C2 has only one thread and gets to the waking after five rounds. */
    private const val ROUNDS = 8

    /** In each round. HotSpot's C2 takes a method after 5,000 calls, later where it has much to compile. */
    private const val WAKES = 8_000

    private const val SHARED = "shared"
    private const val ENDS = "ends"
    private const val THREW = "<message threw IllegalStateException>"

    // One for all, as filling in a stack trace takes far longer than the call.
    private val thrownByBlock = IllegalStateException("from the block")

    private class Counting : LogSink {
        override val name = "counting"
        override val onFailure = SinkFailure.Drop(Duration.ZERO)

        val written = AtomicLong(0)

        /** The lines of [linesFromSharedThreads], without the logger's own on what it dropped before. */
        val shared = AtomicInt(0)

        /** Whether the line whose call or write was ended came through. */
        val hasEnds = AtomicBoolean(false)

        val last = AtomicReference<LogEntry?>(null)

        override fun write(entry: LogEntry, config: SinkConfig): EmptyResult<SinkError> {
            if (place == EndedAt.WRITE.name) DroppedFrames.trap(entry)
            written += 1
            if (entry.message == SHARED) shared += 1
            if (entry.message == ENDS || entry.message == THREW) hasEnds.store(true)
            last.store(entry)
            if (place == EndedAt.WRITTEN.name) DroppedFrames.trap(entry)
            return done
        }
    }

    /** What a log call that wakes the worker comes to last. The worker has its task on the way back out of it. */
    private class Trapping(private val behind: CoroutineDispatcher) : CoroutineDispatcher() {
        override fun dispatch(context: CoroutineContext, block: Runnable) {
            if (place == EndedAt.WAKING.name || place == EndedAt.THROWING.name) DroppedFrames.trap(block)
            unfinished += 1
            behind.dispatch(context, Finishing(block))
            if (place == EndedAt.WOKEN.name) DroppedFrames.trap(block)
        }
    }

    /** [task], which wakes the thread that logs once it is over. Only then does the worker sleep for sure. */
    private class Finishing(private val task: Runnable) : WatchedTask {
        override fun run() {
            task.run()
            unfinished -= 1
            LockSupport.unpark(logging)
        }

        override fun died() {
            (task as? WatchedTask)?.died()
        }
    }

    private val done = Ok(Unit)
    private val logging = Thread.currentThread()

    /** The worker's tasks that wait or run. */
    private val unfinished = AtomicInt(0)
    private var place = ""

    private val start = TimeSource.Monotonic.markNow()

    /** What the program came to and when, for [tellWhereItStands]. */
    private val steps = AtomicReference(emptyList<String>())
    private val wakes = AtomicInt(0)

    private fun step(name: String) = steps.store(steps.load() + "$name at ${start.elapsedNow()}")

    /**
     * Once [programTime] is over, prints where the program stands and ends it. During a round, a count of wakes that
     * still rises is of a slow machine, and one that does not is of a wait that the stacks name.
     */
    private fun tellWhereItStands() {
        Thread.sleep(programTime.inWholeMilliseconds)
        while (true) {
            try {
                val wakesBefore = wakes.load()
                Thread.sleep(2_000)
                println("$place: not over after ${start.elapsedNow()}: ${steps.load()}")
                println("wakes: $wakesBefore, then ${wakes.load()}")
                Thread.getAllStackTraces().forEach { (val key, val value) ->
                    println("${key.name} ${key.state}\n${value.joinToString("\n") { "    at $it" }}")
                }
                // No exit, which may be what hangs.
                Runtime.getRuntime().halt(0)
            } catch (_: OutOfMemoryError) {
                // The heap may be full only for now.
            }
        }
    }

    /** Logs a line whose block throws where that is to be ended, so that the report of that wakes the worker. */
    private fun logWaking(log: TaggedLogger, message: String) =
        log.i { if (place == EndedAt.THROWING.name) throw thrownByBlock else message }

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
        return sink.shared.load()
    }

    /** Whether no more than the write ended, which is a sink that throws to the logger. */
    private fun hasThrownFromWrite(installed: InstalledSink): Boolean {
        val _ = installed.owner.flush(5.seconds)
        val error = (installed.health.value.lastError as? SinkError.Dropped)?.error
        return (error as? Thrown)?.throwable?.message?.contains(DROPPED_FRAME) == true
    }

    @JvmStatic
    fun main(args: Array<String>) {
        place = args.single()
        val _ = thread(isDaemon = true, name = "watch") { tellWhereItStands() }
        val sink = Counting()
        val logger = Logger()
        val terms = SinkTerms(dispatchers = { Trapping(sinkDispatcher()) })
        logger.configureOn(terms) { LoggerConfig(listOf(ConfiguredSink(sink)), onReport = {}) }.assertSuccess()
        val installed = logger.sinks.value.single()
        val log = logger.tag("app")
        repeat(ROUNDS) { round ->
            step("round $round")
            repeat(200_000) { log.i { "warm" } }
            // Waking the worker has to be compiled as well. A call wakes it only once it has written the line before
            // and fallen asleep again: until it takes a line, it still counts as asleep.
            val _ = logger.flush(10.seconds)
            repeat(WAKES) {
                val before = sink.written.load()
                logWaking(log, "warm")
                // No timed park, which takes milliseconds where timers are late, nor a yield, which does on busy cores.
                while (sink.written.load() == before || !installed.isAsleep || unfinished.load() != 0) LockSupport.park()
                wakes += 1
            }
            // The JIT compiles beside this.
            Thread.sleep(300)
        }
        step("last flush before the end of a method")
        val _ = logger.flush(10.seconds)
        val lostBefore = checkNotNull(installed.health.value.dropped)
        sink.hasEnds.store(false)
        step("end of a method")
        val _ = DroppedFrames.endOne { logWaking(log, ENDS) }

        step("look at what still works")
        val wrong = mutableListOf<String>()
        if (!DroppedFrames.hasEnded || place == EndedAt.WRITTEN.name && hasThrownFromWrite(installed)) {
            println(NOTHING_ENDED)
            exitProcess(0)
        }
        val before = sink.written.load()
        log.i { "after" }
        if (!runBlocking { becomesTrue(5.seconds) { sink.written.load() > before } }) wrong += "not written by itself"
        val flushed = logger.flush(5.seconds)
        if (flushed != Ok(Flushed.FullyWritten) && sink.last.load()?.message != "after") wrong += "flush: $flushed"
        val health = installed.health.value
        // Null where the logger says that it cannot know, which is never wrong.
        val lost = health.dropped?.minus(lostBefore)
        val isRight = if (sink.hasEnds.load()) lost == null || lost == 0L else lost != 0L || health.hadNoRoom
        if (!isRight || lost != null && lost !in 0L..1L) wrong += "written: ${sink.hasEnds.load()}, yet $health"
        log.i { "last" }
        val _ = logger.flush(5.seconds)
        if (sink.last.load()?.message != "last") wrong += "last line not written"
        step("lines from shared threads")
        if (linesFromSharedThreads(log, sink, logger) != SHARED_THREADS) wrong += "a thread no longer logs to the sink"
        step("removal")
        logger.configure { LoggerConfig(emptyList()) }.assertSuccess()
        if (!runBlocking { becomesTrue(8.seconds) { installed.isDone } }) wrong += "never closed"
        step("exit")
        println(if (wrong.isEmpty()) FINE else "$place: $wrong")
        exitProcess(0)
    }
}

/**
 * Where a method that ends leaves something undone that the logger has to repair, so a run fails without that repair:
 * before and after a log call hands its sink's worker a task, before it does so for the report of a block that threw,
 * in a write, and once that has the line but has not returned. Inside the queue there is no code of a test's to end one,
 * so for the steps before and after an entry is queued `FullHeapCountProgram` alone fills the heap.
 */
private enum class EndedAt { WAKING, WOKEN, THROWING, WRITE, WRITTEN }

class DroppedFrameJvmTest {
    /**
     * Runs two programs for each of [places], and two more for each where no method ended: on a busy machine the JIT
     * leaves nothing out at a place in many of them, and such a run says nothing about the logger.
     */
    private fun assertGoesOn(vararg places: EndedAt, jvmArgs: List<String> = emptyList()) {
        val end = TimeSource.Monotonic.markNow() + mostTime
        var untested = places.toSet()
        while (untested.isNotEmpty()) {
            assertTrue(end.hasNotPassedNow(), "nothing to test at $untested: no method ended there in $mostTime")
            untested -= endedIn(untested, jvmArgs)
        }
    }

    /** Those of [places] where a method ended in one of two programs, none of which may find anything wrong. */
    private fun endedIn(places: Set<EndedAt>, jvmArgs: List<String>): Set<EndedAt> {
        val runs = places.flatMap { listOf(it, it) }

        val outputs = outputsOf(
            runs.map { listOf(DroppedLoggerFrameProgram::class.java.name, it.name) },
            heap = "64m",
            limit = programTime + 15.seconds,
            withStandardError = false,
            jvmArgs = DROPPED_FRAME_ARGS + jvmArgs,
        ).map { it?.trim() }

        assertEquals(emptyList(), outputs.filterNot { it == FINE || it == NOTHING_ENDED })
        return runs.filterIndexed { index, _ -> outputs[index] == FINE }.toSet()
    }

    @Test
    fun `the logger goes on after a full heap ended a log call that woke its sink without its finally`() =
        assertGoesOn(EndedAt.WAKING, EndedAt.WOKEN)

    @Test
    fun `a queued line never counts as lost where a full heap ended the offer to its sink`() =
        assertEndsAt("SinkRunner::offer")

    @Test
    fun `a queued line never counts as lost where a full heap ended the offer to all sinks`() =
        assertEndsAt("Logger::offer")

    @Test
    fun `a queued line never counts as lost where a full heap ended all but the call of the app`() =
        assertEndsAt("Logger::buildAndSend")

    /** Has [method] and all that it calls end as one, so that what called it is the first to know. */
    private fun assertEndsAt(method: String) = assertGoesOn(
        EndedAt.WAKING,
        EndedAt.WOKEN,
        jvmArgs = DEEP_INLINING + "-XX:CompileCommand=dontinline,com.fromwau.kern.logger.$method",
    )

    @Test
    fun `the logger goes on after a full heap ended the report of a throwing block without its finally`() =
        assertGoesOn(EndedAt.THROWING, jvmArgs = DEEP_INLINING)

    @Test
    fun `the logger goes on after a full heap ended a write of its worker without its finally`() =
        assertGoesOn(EndedAt.WRITE)

    @Test
    fun `a written line never counts as lost where a full heap ended the write before the logger had its answer`() =
        assertGoesOn(
            EndedAt.WRITTEN,
            jvmArgs = DEEP_INLINING + listOf(
                "-XX:CompileCommand=inline,com.fromwau.kern.logger.DroppedLoggerFrameProgram*::write",
                "-XX:CompileCommand=inline,com.fromwau.kern.logger.SinkCalls::hand\$*",
                "-XX:CompileCommand=dontinline,com.fromwau.kern.logger.SinkCalls::hand",
            ),
        )
}
