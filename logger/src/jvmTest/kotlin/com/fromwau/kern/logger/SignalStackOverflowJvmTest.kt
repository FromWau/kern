package com.fromwau.kern.logger

import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertSuccess
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.system.exitProcess
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException

class SignalStackOverflowJvmTest {
    @Test
    fun `a waiting flush still hears of dropped entries after the stack overflowed as one was dropped`() {
        // Whether one overflow meets the wrong place is chance, which so many programs hardly all have.
        val programs = List(8) { listOf(SignalOverflowProgram::class.java.name) }

        // A call that is never compiled needs the most stack, so taking a claim back is what fails first.
        val interpreted = listOf(
            "-XX:CompileCommand=quiet",
            "-XX:CompileCommand=exclude,java.util.concurrent.atomic.AtomicBoolean::set",
        )

        val outputs = outputsOf(
            programs,
            heap = "256m",
            limit = 60.seconds,
            withStandardError = false,
            jvmArgs = interpreted,
        )

        assertEquals(List(programs.size) { "fine\n" }, outputs)
    }
}

/** Drops entries at every depth until the stack is full while a flush waits, with ever new stacks. */
internal object SignalOverflowProgram {
    private const val OVERFLOWS = 60

    // An overflow costs 50 ms on Linux, and on a busy Windows machine a second or more.
    private val time = 20.seconds

    private class Hanging : LogSink {
        override val name = "hanging"
        override val capacity = 4
        override val drop = DropPolicy.Oldest

        val hangs = CountDownLatch(1)

        override fun write(entry: LogEntry, config: SinkConfig): EmptyResult<SinkError> {
            hangs.countDown()
            Thread.sleep(Long.MAX_VALUE)
            return Ok(Unit)
        }
    }

    private fun logUntilFull(log: TaggedLogger): Int {
        log.i { "deep" }
        return logUntilFull(log) + 1
    }

    private fun overflow(log: TaggedLogger, stack: Long) {
        val deep = Thread(
            null,
            {
                try {
                    val _ = logUntilFull(log)
                } catch (_: StackOverflowError) {
                }
            },
            "deep",
            stack,
        )
        deep.start()
        deep.join(20_000)
    }

    /** Whether a dropped entry still starts a signal, which one that began earlier ends before. */
    private fun isSignalled(log: TaggedLogger, signals: AtomicInteger): Boolean {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
        val before = signals.get()
        while (signals.get() == before && System.nanoTime() < deadline) {
            log.i { "dropped" }
            Thread.sleep(1)
        }
        return signals.get() != before
    }

    @JvmStatic
    fun main(args: Array<String>) {
        val sink = Hanging()
        val logger = Logger()
        val signals = AtomicInteger()
        logger.failAt = { step ->
            if (step == Logger.Step.SIGNALLING) {
                val _ = signals.incrementAndGet()
                // Ends the signal without its pause, or few of the drops near the end of the stack would start one.
                throw CancellationException("for a test")
            }
        }
        logger.configure { LoggerConfig(listOf(ConfiguredSink(sink))) }.assertSuccess()
        val log = logger.tag("app")
        log.i { "hangs" }
        sink.hangs.await()
        thread(isDaemon = true) { val _ = logger.flush(5.minutes) }
        check(isSignalled(log, signals)) { "no flush waits" }
        val end = TimeSource.Monotonic.markNow() + time
        val stuck = (0 until OVERFLOWS).asSequence().takeWhile { end.hasNotPassedNow() }.firstOrNull { round ->
            overflow(log, 200_000L + round * 97L)
            !isSignalled(log, signals)
        }
        println(if (stuck == null) "fine" else "no drop is signalled after overflow $stuck")
        exitProcess(0)
    }
}
