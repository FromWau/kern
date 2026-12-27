package com.fromwau.kern.logger

import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.result.errorOrNull
import com.fromwau.kern.result.getOrNull
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.system.exitProcess
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class FlushStackOverflowJvmTest {
    // Whether one overflow meets the wrong place is chance, which so many programs hardly all have.
    private fun outputsOf(call: String): List<String?> =
        outputsOf(
            List(PROGRAMS) { listOf(FlushOverflowProgram::class.java.name, call) },
            heap = "256m",
            limit = 60.seconds,
            withStandardError = false,
        )

    @Test
    fun `the app and the logger go on after flushes on a full stack`() =
        assertEquals(List(PROGRAMS) { "fine\n" }, outputsOf("flush"))

    @Test
    fun `the app and the logger go on after closes on a full stack`() =
        assertEquals(List(PROGRAMS) { "fine\n" }, outputsOf("close"))

    @Test
    fun `a flush that waits ends with the write though closes without time met a full stack`() {
        val program = listOf(WaitingFlushProgram::class.java.name)

        val outputs = outputsOf(List(2) { program }, heap = "256m", limit = 60.seconds, withStandardError = false)

        assertEquals(List(2) { "fine\n" }, outputs)
    }

    @Test
    fun `a sleeping worker writes the queue after a flush or close found too little stack`() {
        val programs = listOf("flush", "close").map { listOf(SleepingWorkerProgram::class.java.name, it) }

        val outputs = outputsOf(programs, heap = "256m", limit = 60.seconds, withStandardError = false)

        assertEquals(List(2) { "fine\n" }, outputs)
    }

    @Test
    fun `a flush or close with little stack never waits for a worker that nothing woke`() {
        val programs = listOf("flush", "close").map { listOf(LongPauseProgram::class.java.name, it) }

        val outputs = outputsOf(programs, heap = "256m", limit = 60.seconds, withStandardError = false)

        assertEquals(List(2) { "fine\n" }, outputs)
    }

    @Test
    fun `an entry counts once however little stack a flush or close found`() {
        val programs = listOf("flush", "close").flatMap { call ->
            listOf(HeldEntriesProgram::class, UnreportedLossProgram::class).map { listOf(it.java.name, call) }
        }

        val outputs = outputsOf(programs, heap = "256m", limit = 60.seconds, withStandardError = false)

        assertEquals(List(4) { "fine\n" }, outputs)
    }

    @Test
    fun `a first flush that finds little stack reports the queue rather than throw`() {
        val programs = listOf(60, 100, 150, 190).map { listOf(FirstPendingProgram::class.java.name, "$it") }

        val outputs = outputsOf(programs, heap = "256m", limit = 60.seconds, withStandardError = false)

        assertEquals(List(4) { "fine\n" }, outputs)
    }

    private companion object {
        const val PROGRAMS = 8
    }
}

/** Fills the stack, then runs [end] in each of the innermost calls on the way back, as a `finally` might. */
private fun fillThen(log: TaggedLogger, end: () -> Unit): Int {
    val fromInnermost = try {
        log.i { "deep" }
        fillThen(log, end) + 1
    } catch (_: StackOverflowError) {
        0
    }
    if (fromInnermost < INNERMOST) {
        try {
            end()
        } catch (_: StackOverflowError) {
        }
    }
    // How many calls it is from the innermost one, which found the stack full.
    return fromInnermost
}

private const val INNERMOST = 100

private fun runDeep(stack: Long, block: () -> Unit) {
    val deep = Thread(null, block, "deep", stack)
    deep.start()
    deep.join(20_000)
}

/** Closes without time on a full stack while a flush on another thread waits for a write under way. */
internal object WaitingFlushProgram {
    private const val ROUNDS = 20

    private class Held : LogSink {
        override val name = "held"

        val writes = CountDownLatch(1)
        val goOn = CountDownLatch(1)

        override fun write(entry: LogEntry, config: SinkConfig): EmptyResult<SinkError> {
            writes.countDown()
            goOn.await()
            return Ok(Unit)
        }
    }

    private fun isEnded(round: Int): Boolean {
        val sink = Held()
        val logger = Logger()
        logger.configure { LoggerConfig(listOf(ConfiguredSink(sink))) }.assertSuccess()
        val installed = logger.sinks.value.single()
        val log = logger.tag("app")
        log.i { "held" }
        sink.writes.await()
        val flushed = CountDownLatch(1)
        val _ = thread(isDaemon = true) {
            val _ = logger.flush(5.minutes)
            flushed.countDown()
        }
        while (!installed.isWaitedFor) Thread.sleep(1)
        // Counted as waiting a moment before it does.
        Thread.sleep(20)
        runDeep(200_000L + round * 97L) { val _ = fillThen(log) { val _ = logger.close(Duration.ZERO) } }
        sink.goOn.countDown()
        return flushed.await(10, TimeUnit.SECONDS)
    }

    @JvmStatic
    fun main(args: Array<String>) {
        val stuck = (0 until ROUNDS).firstOrNull { !isEnded(it) }
        println(if (stuck == null) "fine" else "the flush still waits after overflow $stuck")
        exitProcess(0)
    }
}

/** Runs [call] where there is no longer room for [levels] of the logger's own check. */
private fun withLess(levels: Int, call: () -> Unit): Int {
    val hasMore = try {
        requireStackRoom(levels)
        true
    } catch (_: StackOverflowError) {
        false
    }
    if (hasMore) return withLess(levels, call) + 1
    call()
    return 0
}

/** A logger whose one sink has three entries queued and sleeps after its first write failed. */
private fun pausedLogger(sink: Recorder): Logger {
    val logger = Logger()
    logger.configure { LoggerConfig(listOf(ConfiguredSink(sink))) }.assertSuccess()
    repeat(3) { logger.tag("app").i { "queued" } }
    while (sink.attempts == 0 || !logger.sinks.value.single().isAsleep) Thread.sleep(1)
    return logger
}

private fun failingOnce(pause: Duration) = Recorder(
    onFailure = SinkFailure.Retry(pause),
    failWith = { attempt, _ -> refused.takeIf { attempt == 1 } },
)

/** Flushes or closes with little stack left while the worker sleeps for longer than the call may take. */
internal object LongPauseProgram {
    private val timeout = 10.seconds

    private fun isFine(room: Int, isFlush: Boolean): Boolean {
        val sink = failingOnce(pause = 10.minutes)
        val logger = pausedLogger(sink)
        var took = Duration.INFINITE
        runDeep(300_000L) {
            val _ = withLess(room) {
                val start = TimeSource.Monotonic.markNow()
                val _ = if (isFlush) logger.flush(timeout) else logger.close(timeout)
                took = start.elapsedNow()
            }
        }
        return took < timeout && logger.sinks.value.single().health.value.dropped == 0L
    }

    @JvmStatic
    fun main(args: Array<String>) {
        val waited = (200..290 step 5).firstOrNull { !isFine(it, isFlush = args.single() == "flush") }
        println(if (waited == null) "fine" else "waited for nothing with less room than $waited")
        exitProcess(0)
    }
}

// Each step of a flush or close runs out of stack within a few levels of its own, which move as code is compiled.
private val everyRoom = List(3) { (1..60) + (70..320 step 10) }.flatten()

/** [call]s with less than [room] left, whether that returns or throws. */
private fun callWithLess(room: Int, call: () -> Unit) = runDeep(300_000L) {
    try {
        val _ = withLess(room, call)
    } catch (_: StackOverflowError) {
    }
}

private fun lostIn(flushed: Result<Flushed, FlushError>?): Long =
    (flushed?.errorOrNull() as? FlushError.Lost)?.lost?.values?.sum() ?: 0

/** Flushes or closes with little stack left while entries are held. */
internal object HeldEntriesProgram {
    private const val HELD = 3

    private fun wrongAt(room: Int, isFlush: Boolean): String? {
        val sink = Recorder()
        val logger = Logger()
        logger.configure { LoggerConfig(listOf(ConfiguredSink(sink))) }.assertSuccess()
        logger.holdUntilConfigured()
        repeat(HELD) { logger.tag("app").i { "held" } }
        callWithLess(room) { val _ = if (isFlush) logger.flush(30.seconds) else logger.close(30.seconds) }
        val _ = logger.flush()
        val written = sink.messages.size
        val dropped = logger.sinks.value.single().health.value.dropped
        return if (written == HELD && dropped == 0L) null else "room $room: $written written, $dropped dropped"
    }

    @JvmStatic
    fun main(args: Array<String>) {
        println(everyRoom.firstNotNullOfOrNull { wrongAt(it, isFlush = args.single() == "flush") } ?: "fine")
        exitProcess(0)
    }
}

/** Flushes or closes with little stack left while a loss is yet to be reported. */
internal object UnreportedLossProgram {
    private fun wrongAt(room: Int, isFlush: Boolean): String? {
        val sink = Recorder(failWith = { attempt, _ -> refused.takeIf { attempt == 1 } })
        val logger = Logger()
        logger.configure { LoggerConfig(listOf(ConfiguredSink(sink))) }.assertSuccess()
        logger.tag("app").i { "lost" }
        val installed = logger.sinks.value.single()
        while (installed.health.value.dropped == 0L) Thread.sleep(1)
        var reported = 0L
        callWithLess(room) {
            if (isFlush) {
                reported += lostIn(logger.flush(1.seconds))
            } else {
                val errors = logger.close(1.seconds).errorOrNull()?.errors?.values?.flatten().orEmpty()
                reported += errors.filterIsInstance<SinkError.Lost>().sumOf { it.count }
            }
        }
        reported += lostIn(logger.flush())
        return if (reported == 1L) null else "room $room: reported $reported times"
    }

    @JvmStatic
    fun main(args: Array<String>) {
        println(everyRoom.firstNotNullOfOrNull { wrongAt(it, isFlush = args.single() == "flush") } ?: "fine")
        exitProcess(0)
    }
}

/** The first flush of a program that has something to report as pending, with little stack left. */
internal object FirstPendingProgram {
    @JvmStatic
    fun main(args: Array<String>) {
        val logger = pausedLogger(failingOnce(pause = 10.minutes))
        var outcome = "nothing returned"
        runDeep(300_000L) {
            val _ = withLess(args.single().toInt()) {
                outcome = try {
                    val pending = logger.flush(Duration.ZERO).getOrNull()
                    if ((pending as? Flushed.StillQueued)?.pending?.values?.single()?.count == 3) "fine" else "$pending"
                } catch (e: StackOverflowError) {
                    "threw $e"
                }
            }
        }
        println(outcome)
        exitProcess(0)
    }
}

/** Flushes or closes with little stack left while the worker waits for a retry, and calls the logger no more. */
internal object SleepingWorkerProgram {
    // Around what the logger looks for before a launch, and some of it further down than the call that asks.
    private val rooms = listOf(120, 160, 200, 205, 210, 220, 240, 260)

    private fun isWritten(room: Int, isFlush: Boolean): Boolean {
        val sink = failingOnce(pause = 200.milliseconds)
        val logger = pausedLogger(sink)
        runDeep(300_000L) {
            val _ = withLess(room) { val _ = if (isFlush) logger.flush(1.seconds) else logger.close(1.seconds) }
        }
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (sink.messages.size < 3 && System.nanoTime() < end) Thread.sleep(5)
        return sink.messages.size == 3
    }

    @JvmStatic
    fun main(args: Array<String>) {
        val stranded = rooms.filterNot { isWritten(it, isFlush = args.single() == "flush") }
        println(if (stranded.isEmpty()) "fine" else "nothing is written after a call with less room than $stranded")
        exitProcess(0)
    }
}

/** Flushes or closes on a full stack, with ever new stacks. */
internal object FlushOverflowProgram {
    private const val OVERFLOWS = 3

    /** What no longer works, or null. */
    private fun broken(logger: Logger): String? {
        val started = CountDownLatch(200)
        val app = CoroutineScope(Dispatchers.IO)
        repeat(200) { val _ = app.launch { started.countDown() } }
        if (!started.await(5, TimeUnit.SECONDS)) return "coroutines of the app do not run"
        logger.tag("app").i { "after" }
        val flushed = logger.flush()
        return if (flushed == Ok(Flushed.FullyWritten)) null else "a flush gives $flushed"
    }

    @JvmStatic
    fun main(args: Array<String>) {
        val broken = (0 until OVERFLOWS).firstNotNullOfOrNull { round ->
            val logger = Logger()
            logger.configure { LoggerConfig(listOf(ConfiguredSink(Recorder()))) }.assertSuccess()
            val end: () -> Unit = when (args.single()) {
                "flush" -> ({ val _ = logger.flush(Duration.ZERO) })
                else -> ({ val _ = logger.close(1.milliseconds) })
            }
            runDeep(200_000L + round * 97L) { val _ = fillThen(logger.tag("app"), end) }
            // The losses of the full stack, which are not what is asked here.
            val _ = logger.flush()
            broken(logger)?.let { "$it after overflow $round" }
        }
        println(broken ?: "fine")
        exitProcess(0)
    }
}
