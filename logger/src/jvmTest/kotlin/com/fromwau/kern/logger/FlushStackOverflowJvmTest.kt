package com.fromwau.kern.logger

import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertSuccess
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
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

    private companion object {
        const val PROGRAMS = 8
    }
}

/** Fills the stack, then flushes or closes in each of the innermost calls on the way back, as a `finally` might. */
internal object FlushOverflowProgram {
    private const val OVERFLOWS = 3
    private const val INNERMOST = 100

    /** How many calls it is from the innermost one, which found the stack full. */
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
        return fromInnermost
    }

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
            val deep = Thread(null, { val _ = fillThen(logger.tag("app"), end) }, "deep", 200_000L + round * 97L)
            deep.start()
            deep.join(20_000)
            // The losses of the full stack, which are not what is asked here.
            val _ = logger.flush()
            broken(logger)?.let { "$it after overflow $round" }
        }
        println(broken ?: "fine")
        exitProcess(0)
    }
}
