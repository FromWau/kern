package com.fromwau.kern.logger

import com.fromwau.kern.result.Err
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

/** Flushes or closes on a full stack, with ever new stacks. */
internal object FlushOverflowProgram {
    private const val OVERFLOWS = 3

    /** What no longer works, or null. */
    private fun broken(logger: Logger): String? {
        val started = CountDownLatch(200)
        val app = CoroutineScope(Dispatchers.IO)
        repeat(200) { val _ = app.launch { started.countDown() } }
        if (!started.await(5, TimeUnit.SECONDS)) return "coroutines of the app do not run"
        val sink = logger.sinks.value.single().sink as Recorder
        logger.tag("app").i { "after" }
        val flushed = logger.flush()
        val installed = logger.sinks.value.single()
        val health = installed.health.value
        val error = SinkError.Lost(health.dropped, hadNoRoom = health.hadNoRoom)
        val lost = Err(FlushError.Lost(mapOf(installed.name to error), emptyMap()))
        val isRight = flushed == if (error == SinkError.Lost(0)) Ok(Flushed.FullyWritten) else lost
        return if (isRight && sink.messages.last() == "after") null else "a flush gives $flushed for $health"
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
            broken(logger)?.let { "$it after overflow $round" }
        }
        println(broken ?: "fine")
        exitProcess(0)
    }
}
