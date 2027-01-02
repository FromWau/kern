package com.fromwau.kern.logger

import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.result.errorOrNull
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.thread
import kotlin.system.exitProcess
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/** Runs [call] once the stack is full, in each of the [innermost] calls on the way back, and then [after] with room. */
internal fun onFullStack(innermost: Int, after: () -> Unit = {}, call: () -> Unit) {
    fun fill(): Int {
        val fromInnermost = try {
            fill() + 1
        } catch (_: StackOverflowError) {
            0
        }
        if (fromInnermost < innermost) call()
        return fromInnermost
    }
    val deep = Thread(null, {
        val _ = fill()
        after()
    }, "deep", 300_000L)
    deep.start()
    deep.join(20_000)
}

/**
 * Whether a call of the app's to the logger began before this was thrown. One that had no room to begin has the
 * function it called as the innermost of its trace, and the logger nowhere else.
 */
private fun StackOverflowError.isFromInside(): Boolean =
    stackTrace.drop(1).any { it.className == Logger::class.java.name || it.className == TaggedLogger::class.java.name }

/** What the calls threw, kept without a call as they are caught with no room for one, to be looked at later. */
internal class Overflows {
    @JvmField
    val all = arrayOfNulls<StackOverflowError>(10_000)

    @JvmField
    var count = 0

    /** Where one came from the inside of a log call, or null. */
    fun leak(): String? =
        all.take(count).firstOrNull { it!!.isFromInside() }?.let { "threw at ${it.stackTrace.take(5)}" }
}

/**
 * Logs once to each of many loggers from a full stack and prints whether every entry is written, or noted as maybe lost
 * and told of by all that should. Two of the sinks take the entry, the second of them only for its tag.
 */
internal object NoRoomProgram {
    private const val ROUNDS = 6
    private const val LOGGERS = 150

    private val configs = mapOf(
        "by level" to SinkConfig(),
        "too severe" to SinkConfig(LogLevel.ERROR),
        "by tag" to SinkConfig(LogLevel.ERROR, tags = mapOf("app" to LogLevel.DEBUG)),
        "too severe for any tag" to SinkConfig(LogLevel.ERROR, tags = mapOf("app" to LogLevel.WARN)),
    )

    private class Target {
        private val logger = Logger().also { logger ->
            logger.configure { LoggerConfig(configs.map { (key, value) -> ConfiguredSink(Recorder(key), value) }) }
                .assertSuccess()
        }

        // Fields, as the calls that read them have no room for one.
        @JvmField
        val log = logger.tag("app")

        /** Whether the call had no room to begin, of which there was no log call. */
        @JvmField
        var hasThrown = false

        val hasNoted: Boolean
            get() = logger.sinks.value.any { it.health.value.hadNoRoom }

        fun wrong(): List<String> {
            log.i { "after" }
            val lost = (logger.flush(5.seconds).errorOrNull() as? FlushError.Lost)?.lost.orEmpty()
            val closed = (logger.close(5.seconds).errorOrNull() as? CloseError.Failed)?.errors.orEmpty()
            return logger.sinks.value.mapNotNull { installed ->
                wrongOf(installed, lost[installed.name], closed[installed.name].orEmpty())
                    ?.let { "${installed.name}: $it, thrown: $hasThrown" }
            }
        }

        private fun wrongOf(installed: InstalledSink, lost: SinkError.Lost?, closed: List<SinkError>): String? {
            val entries = (installed.sink as Recorder).entries
            val health = installed.health.value
            val written = entries.count { it.message == "deep" }
            val answer = SinkError.Lost(0, hadNoRoom = true).takeIf { health.hadNoRoom }
            return when {
                installed.name.startsWith("too severe") ->
                    "got or misses one it does not take: $health"
                        .takeIf { entries.isNotEmpty() || health != SinkHealth() }
                written > 1 -> "written $written times"
                written == 0 && !hasThrown && !health.hadNoRoom -> "nothing said of a lost entry"
                health != SinkHealth(hadNoRoom = health.hadNoRoom) -> "$health"
                entries.any { it.warnsOfNoRoom } != health.hadNoRoom -> "$health, yet warned: ${!health.hadNoRoom}"
                lost != answer || closed != listOfNotNull(answer) -> "answered $lost and $closed instead of $answer"
                entries.none { it.message == "after" } -> "silent after it"
                else -> null
            }
        }
    }

    private val message: () -> String = { "deep" }

    @JvmField
    var next = 0

    @JvmField
    val overflows = Overflows()

    @JvmStatic
    fun main(args: Array<String>) {
        // Loads the rest.
        val _ = Target().apply { log.i(message = message) }.wrong()
        var noted = 0
        val wrong = List(ROUNDS) {
            next = 0
            val targets = Array(LOGGERS) { Target() }
            onFullStack(innermost = LOGGERS) {
                if (next == LOGGERS) return@onFullStack
                val target = targets[next++]
                try {
                    target.log.i(message = message)
                } catch (e: StackOverflowError) {
                    target.hasThrown = true
                    overflows.all[overflows.count++] = e
                }
            }
            noted += targets.count { it.hasNoted }
            targets.flatMap { it.wrong() }
        }.flatten()
        val leak = overflows.leak()
        val isBounded = overflows.count < ROUNDS * LOGGERS / 10
        val isFine = wrong.isEmpty() && noted > 0 && leak == null && isBounded
        println(if (isFine) "fine" else "${wrong.take(5)}, $noted noted, $leak, ${overflows.count} thrown")
        exitProcess(0)
    }
}

/** Logs from several full stacks at once and prints whether an entry went out twice or the logger fell silent. */
internal object SeveralNoRoomProgram {
    private const val ROUNDS = 10
    private const val CALLS = 200

    /** What thread [number] logs with, in fields as in [NoRoomProgram]. */
    private class Caller(number: Int, @JvmField val log: TaggedLogger) {
        @JvmField
        var tries = 0

        @JvmField
        val overflows = Overflows()

        @JvmField
        val texts = Array(ROUNDS * CALLS + 1) { "deep $number $it" }

        /** Another one for each call, made before. */
        @JvmField
        val message: () -> String = { texts[tries] }

        fun logDeep() = onFullStack(innermost = CALLS) {
            try {
                tries++
                log.i(message = message)
            } catch (e: StackOverflowError) {
                overflows.all[overflows.count++] = e
            }
        }
    }

    @JvmStatic
    fun main(args: Array<String>) {
        val sink = Recorder(capacity = 1_000_000)
        val logger = Logger()
        logger.configure { LoggerConfig(listOf(ConfiguredSink(sink))) }.assertSuccess()
        logger.tag("app").i { "loads the rest" }
        val _ = logger.flush()
        val callers = List(4) { Caller(it, logger.tag("app")) }
        callers.map { caller -> thread { repeat(ROUNDS) { caller.logDeep() } } }.forEach { it.join() }
        logger.tag("app").i { "after" }
        val _ = logger.flush()

        val logged = callers.sumOf { it.tries - it.overflows.count }
        val written = sink.messages.filter { it.startsWith("deep") }
        val health = logger.sinks.value.single().health.value
        val leak = callers.firstNotNullOfOrNull { it.overflows.leak() }
        val wrong = when {
            !health.hadNoRoom -> "nothing had no room"
            written.toSet().size < written.size -> "one went out twice"
            !health.accountsFor(logged, written.size) -> "${written.size} written of $logged: $health"
            "after" !in sink.messages -> "silent after it"
            else -> leak
        }
        println(wrong ?: "fine")
        exitProcess(0)
    }
}

/** Flushes and closes from a full stack and prints what else than a typed error or a result came of it. */
internal object NoRoomToWaitProgram {
    @JvmField
    var refused = 0

    @JvmField
    var thrown: Throwable? = null

    private var refusedWithRoom: Any? = null

    @JvmStatic
    fun main(args: Array<String>) {
        val sink = Recorder()
        val logger = Logger()
        logger.configure { LoggerConfig(listOf(ConfiguredSink(sink))) }.assertSuccess()
        val installed = logger.sinks.value.single()
        val calls = mapOf(
            "flush" to { logger.flush(Duration.ZERO) == Err(FlushError.NoRoom) },
            "close" to { logger.close(Duration.ZERO) == Err(CloseError.NoRoom) },
            "sink" to { installed.close(Duration.ZERO) == Err(CloseError.NoRoom) },
        )
        val call = calls.getValue(args.single())
        logger.tag("app").i { "loads the rest" }
        repeat(3) { val _ = call() }
        repeat(10) {
            val askAgain = {
                val flushed = logger.flush(5.seconds).errorOrNull()
                if (flushed is FlushError.CalledFromSink || flushed is FlushError.NoRoom) refusedWithRoom = flushed
            }
            onFullStack(innermost = 300, after = askAgain) {
                try {
                    if (call()) refused++
                } catch (e: StackOverflowError) {
                    // Its own frame did not fit where the logger is no part of the trace.
                    if (e.stackTrace.drop(1).any { it.methodName == "flush" || it.methodName == "close" }) thrown = e
                }
            }
        }
        logger.tag("app").i { "after" }
        val _ = logger.flush(5.seconds)
        val wrong = when {
            refused == 0 -> "never refused"
            thrown != null -> "threw at ${thrown!!.stackTrace.take(4)}"
            refusedWithRoom != null -> "refused with room: $refusedWithRoom"
            "after" !in sink.messages -> "silent after it"
            else -> null
        }
        println(wrong ?: "fine")
        exitProcess(0)
    }
}

/** Flushes from a full stack while a sink hangs and prints how often the time was said to be over too early. */
internal object EarlyTimeoutProgram {
    private const val WAIT_NANOS = 30_000_000L

    /** After so many calls in a row that waited to the end there is room, and those further out show nothing new. */
    private const val ENOUGH = 10

    @JvmField
    var early = 0

    @JvmField
    var refused = 0

    @JvmField
    var waited = 0

    @JvmStatic
    fun main(args: Array<String>) {
        val isHanging = CountDownLatch(1)
        val hanging = LogSink("hanging") { _, _ ->
            isHanging.countDown()
            Thread.sleep(3_600_000)
            Ok(Unit)
        }
        val logger = Logger()
        logger.configure { LoggerConfig(listOf(ConfiguredSink(hanging))) }.assertSuccess()
        logger.tag("app").i { "hangs" }
        isHanging.await()
        val wait = WAIT_NANOS.nanoseconds
        repeat(3) { val _ = logger.flush(wait) }
        repeat(10) {
            waited = 0
            onFullStack(innermost = 300) {
                if (waited == ENOUGH) return@onFullStack
                val start = System.nanoTime()
                val flushed = try {
                    logger.flush(wait)
                } catch (_: StackOverflowError) {
                    null
                }
                val took = System.nanoTime() - start
                if (flushed is Err) refused++
                if (flushed is Ok && took < WAIT_NANOS) early++
                if (flushed is Ok && took >= WAIT_NANOS) waited++ else waited = 0
            }
        }
        println(if (refused > 0 && early == 0) "fine" else "$early too early, $refused refused")
        exitProcess(0)
    }
}

/** Waits from a full stack for an answer that never comes and prints how often one came before the time was over. */
internal object EarlyAnswerProgram {
    private const val WAIT_NANOS = 30_000_000L

    /** As in [EarlyTimeoutProgram]. */
    private const val ENOUGH = 10

    private val waiter = Waiter()

    @JvmField
    var early = 0

    @JvmField
    var cutShort = 0

    @JvmField
    var waited = 0

    @JvmStatic
    fun main(args: Array<String>) {
        val wait = WAIT_NANOS.nanoseconds
        fun ask(): String? {
            val never = SinkWait(look = { _, _ -> null }, soFar = { "so far" })
            return Asked(never, TimeSource.Monotonic.markNow() + wait, waiter, { "here" }, { "so far" }).block()
        }
        repeat(3) { val _ = ask() }
        repeat(10) {
            waited = 0
            onFullStack(innermost = 300) {
                if (waited == ENOUGH) return@onFullStack
                val start = System.nanoTime()
                val answer = try {
                    ask()
                } catch (_: StackOverflowError) {
                    // No room to begin the wait.
                    return@onFullStack
                }
                val isOver = System.nanoTime() - start >= WAIT_NANOS
                if (answer == null) cutShort++ else if (!isOver) early++
                if (answer != null && isOver) waited++ else waited = 0
            }
        }
        println(if (cutShort > 0 && early == 0) "fine" else "$early too early, $cutShort cut short")
        exitProcess(0)
    }
}

/** Logs, or ends a hold, from a full stack while entries are held, and prints what is neither there once nor lost. */
internal object HeldNoRoomProgram {
    private const val HELD = 3
    private const val LOGGERS = 150

    internal class Holding {
        val sink = Recorder()

        @JvmField
        val logger = Logger().also { logger ->
            logger.configure { LoggerConfig(listOf(ConfiguredSink(sink))) }.assertSuccess()
            logger.holdUntilConfigured()
        }

        @JvmField
        val log = logger.tag("app")

        init {
            repeat(HELD) { log.i(message = message) }
        }

        /** What is wrong once there is room, where [logged] entries were logged; null for nothing. */
        fun wrong(logged: Int): String? {
            val _ = logger.flush(5.seconds)
            val written = sink.messages.count { it == "held" }
            val health = logger.sinks.value.single().health.value
            return "$written written of $logged: $health".takeUnless { health.accountsFor(logged, written) }
        }
    }

    private val message: () -> String = { "held" }

    @JvmField
    var next = 0

    @JvmField
    val overflows = Overflows()

    /** Has each call end the hold of a logger of its own. */
    private fun wrongAfter(end: (Logger) -> Unit): String? {
        next = 0
        val all = Array(LOGGERS) { Holding() }
        onFullStack(innermost = LOGGERS) { if (next < LOGGERS) end(all[next++].logger) }
        return all.firstNotNullOfOrNull { it.wrong(HELD) }
    }

    /** Has each call log to one logger that holds. */
    private fun wrongAfterLogging(): String? {
        next = 0
        overflows.count = 0
        val holding = Holding()
        onFullStack(innermost = 300) {
            try {
                next++
                holding.log.i(message = message)
            } catch (e: StackOverflowError) {
                overflows.all[overflows.count++] = e
            }
        }
        val logged = HELD + next - overflows.count
        return holding.wrong(logged) ?: overflows.leak()
    }

    @JvmStatic
    fun main(args: Array<String>) {
        val round: () -> String? = when (args.single()) {
            "log" -> ::wrongAfterLogging
            // A short wait, as a flush that cannot unpark the sink's thread is answered at that thread's next look, a
            // second later. What it leaves queued is written, and counted, once there is room.
            "flush" -> ({ wrongAfter { val _ = it.flush(20.milliseconds) } })
            else -> ({ wrongAfter { val _ = it.close(5.seconds) } })
        }
        println((0 until 6).firstNotNullOfOrNull { round() } ?: "fine")
        exitProcess(0)
    }
}

/** Removes sinks on a full stack and prints whether each still ends once there is room to catch up. */
internal object RemovalNoRoomProgram {
    private const val SINKS = 200

    @JvmField
    val all = Array(SINKS + 1) { RunnerUnderTest(Recorder()) }

    @JvmField
    var next = 0

    /** Whether each removal returned. One that did not had no room to begin. */
    @JvmField
    val hasReturned = BooleanArray(all.size)

    @JvmStatic
    fun main(args: Array<String>) {
        val by = TimeSource.Monotonic.markNow() + 5.seconds
        // Loads what the full stack would break for good.
        all.last().runner.remove(by)
        onFullStack(innermost = SINKS) {
            if (next == SINKS) return@onFullStack
            val index = next++
            all[index].runner.remove(by)
            hasReturned[index] = true
        }
        val removed = (0..<next).filter { hasReturned[it] }.map { all[it].runner }
        val behind = removed.count { it.isBehind }
        removed.forEach { it.catchUp() }
        val end = System.nanoTime() + 10.seconds.inWholeNanoseconds
        while (System.nanoTime() < end && removed.any { !it.isDead }) Thread.sleep(10)
        val stuck = removed.count { !it.isDead }
        println(if (stuck == 0 && behind > 0) "fine" else "$stuck of ${removed.size} never end, $behind were behind")
        exitProcess(0)
    }
}

/**
 * Removes the sink of loggers by a configure on a full stack, and prints whether each call changed nothing or all,
 * threw nothing from its inside, and had the sink end once there is room.
 */
internal object ConfigureNoRoomProgram {
    private const val LOGGERS = 200

    // Stays, as only a sink that takes a log call has that call make up for what found no room.
    private val kept = LogSink("kept") { _, _ -> Ok(Unit) }
    private val onlyKept = LoggerConfig(listOf(ConfiguredSink(kept)))

    @JvmField
    val removeOther: (LoggerConfig) -> LoggerConfig = { onlyKept }

    @JvmField
    val all = Array(LOGGERS + 1) {
        Logger().also { it.configure { LoggerConfig(listOf(ConfiguredSink(Recorder()), ConfiguredSink(kept))) }.assertSuccess() }
    }

    @JvmField
    val answers = arrayOfNulls<Any>(all.size)

    @JvmField
    var next = 0

    @JvmField
    val overflows = Overflows()

    @JvmStatic
    fun main(args: Array<String>) {
        val handles = all.map { it.sinks.value.first() }
        // Loads what the full stack would break for good.
        all.last().configure(removeOther).assertSuccess()
        onFullStack(innermost = LOGGERS) {
            if (next == LOGGERS) return@onFullStack
            val index = next++
            try {
                answers[index] = all[index].configure(removeOther)
            } catch (e: StackOverflowError) {
                overflows.all[overflows.count++] = e
            }
        }
        val applied = (0..<next).filter { all[it].inForce.sinks.size == 1 }
        val told = (0..<next).filter { answers[it] == Ok(Unit) }
        val refused = answers.count { it == Err(ConfigError.NoRoom) }
        applied.forEach { if (it % 2 == 0) all[it].flush(5.seconds) else all[it].tag("app").i { "after" } }
        val end = System.nanoTime() + 10.seconds.inWholeNanoseconds
        fun stuck() = applied.count { handles[it].state.value !is SinkState.Done || all[it].sinks.value.size != 1 }
        while (System.nanoTime() < end && stuck() > 0) Thread.sleep(10)
        val wrong = when {
            applied != told -> "${applied.size} applied, ${told.size} said so"
            stuck() > 0 -> "${stuck()} of ${applied.size} never end"
            refused == 0 -> "never refused"
            refused + told.size + overflows.count != next -> "$refused refused, ${told.size} done of $next"
            else -> overflows.leak()
        }
        println(wrong ?: "fine")
        exitProcess(0)
    }
}

/** Uses [Log] first where there is no stack to make it, then with room, and prints whether that made one that works. */
@OptIn(ExperimentalAtomicApi::class)
internal object FirstUseNoRoomProgram {
    // Kept without a call, as it is caught with no room for one.
    private var inMaking: StackOverflowError? = null
    private var isMade = false

    private fun fill(): Int {
        val depth = try {
            fill() + 1
        } catch (_: StackOverflowError) {
            0
        }
        // From the innermost frame outwards, until there is room.
        if (!isMade) {
            try {
                val _ = Log
                isMade = true
            } catch (e: StackOverflowError) {
                inMaking = e
            }
        }
        return depth
    }

    @JvmStatic
    fun main(args: Array<String>) {
        // Loads the classes, as one that first loads on a full stack can stay broken.
        val _ = Logger().configure { LoggerConfig(emptyList()) }
        val _ = MakingLog.made.load()
        // The file of Log, without a use of it.
        val _ = Class.forName("com.fromwau.kern.logger.LogKt")

        val deep = Thread(null, { val _ = fill() }, "deep", 300_000L)
        deep.start()
        deep.join(20_000)

        val written = mutableListOf<String>()
        val sink = LogSink("list") { entry, _ ->
            written += entry.message
            Ok(Unit)
        }
        Log.configure { LoggerConfig(listOf(ConfiguredSink(sink))) }.assertSuccess()
        Log.tag("app").i { "after" }
        val flushed = Log.flush()
        val makers = inMaking?.stackTrace.orEmpty().map { it.methodName }
        println(
            when {
                "makeLog" !in makers -> "no first use failed as it made the logger: $makers"
                !isMade -> "no use made the logger"
                flushed != Ok(Flushed.FullyWritten) || written != listOf("after") -> "$flushed $written"
                else -> "fine"
            },
        )
        exitProcess(0)
    }
}

/** What a full stack costs: the entry of a log call, which its sinks say, or the answer of a flush or close. */
class NoRoomJvmTest {
    private fun assertFine(vararg program: String) {
        val outputs =
            outputsOf(List(3) { program.toList() }, heap = "256m", limit = 60.seconds, withStandardError = false)

        assertEquals(List(3) { "fine" }, outputs.map { it?.trimEnd()?.lines()?.last() ?: DID_NOT_END })
    }

    @Test
    fun `every entry logged on a full stack is written or noted as lost and told of`() =
        assertFine(NoRoomProgram::class.java.name)

    @Test
    fun `no entry logged on several full stacks at once goes out twice and the logger goes on`() =
        assertFine(SeveralNoRoomProgram::class.java.name)

    @Test
    fun `a removal on a full stack is made up for once there is room`() =
        assertFine(RemovalNoRoomProgram::class.java.name)

    @Test
    fun `a configure on a full stack changes nothing or all and its removed sinks end`() =
        assertFine(ConfigureNoRoomProgram::class.java.name)

    @Test
    fun `the use of Log after a first one on a full stack makes it`() =
        assertFine(FirstUseNoRoomProgram::class.java.name)

    @Test
    fun `a configure whose block throws a VirtualMachineError of its own returns NoRoom`() {
        val logger = testLogger()

        assertEquals(Err(ConfigError.NoRoom), logger.configure { throw InternalError("the app's own") })
        assertEquals(emptyList(), logger.sinks.value)
    }

    @Test
    fun `an entry of a hold is written once or noted as lost however little stack its log call found`() =
        assertFine(HeldNoRoomProgram::class.java.name, "log")

    @Test
    fun `an entry of a hold is written once or noted as lost however little stack the flush that ends it found`() =
        assertFine(HeldNoRoomProgram::class.java.name, "flush")

    @Test
    fun `an entry of a hold is written once or noted as lost however little stack the close that ends it found`() =
        assertFine(HeldNoRoomProgram::class.java.name, "close")

    @Test
    fun `a flush on a full stack returns a typed error`() = assertFine(NoRoomToWaitProgram::class.java.name, "flush")

    @Test
    fun `a close on a full stack returns a typed error`() = assertFine(NoRoomToWaitProgram::class.java.name, "close")

    @Test
    fun `a close of one sink on a full stack returns a typed error`() =
        assertFine(NoRoomToWaitProgram::class.java.name, "sink")

    @Test
    fun `a flush on a full stack never says that its time is over before it is`() =
        assertFine(EarlyTimeoutProgram::class.java.name)

    @Test
    fun `a wait that a full stack cuts short has no answer`() = assertFine(EarlyAnswerProgram::class.java.name)
}
