package com.fromwau.kern.logger

import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertSuccess
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicReference

/**
 * A program whose code has hardly run yet, so the logger's and the dispatcher's classes load on the full stack. It
 * overflows several times, logging the error at every level on the way out, and says after each what no longer works.
 */
internal object OverflowingProgram {
    private const val STACK = 250_000L

    private class Counting : LogSink {
        override val name = "counting"

        val last = AtomicReference("")

        override fun write(entry: LogEntry, config: SinkConfig): EmptyResult<SinkError> {
            last.set(entry.message)
            return Ok(Unit)
        }
    }

    private val log = Log.tag("app")

    private fun recurse(depth: Int): Int = try {
        recurse(depth + 1) + 1
    } catch (e: StackOverflowError) {
        log.e(e) { "overflowed at $depth" }
        throw e
    }

    private fun overflow() {
        val deep = Thread(
            null,
            {
                try {
                    val _ = recurse(0)
                } catch (_: StackOverflowError) {
                }
            },
            "deep",
            STACK,
        )
        deep.start()
        deep.join(20_000)
        if (deep.isAlive) end("the overflowing thread hangs", code = 3)
    }

    private fun end(message: String, code: Int): Nothing {
        println(message)
        exitProcess(code)
    }

    @JvmStatic
    fun main(args: Array<String>) {
        val sink = Counting()
        Log.configure { LoggerConfig(listOf(ConfiguredSink(sink))) }.assertSuccess()
        // A template too, as the JVM can link none any more once its first one failed on a full stack.
        repeat(3) { log.i { "call $it" } }
        repeat(args.single().toInt()) { round ->
            overflow()
            log.e { "after $round" }
            val flushed = Log.flush(5.seconds)
            val last = sink.last.get()
            if (last != "after $round") end("silent after overflow $round: $flushed, last \"$last\"", code = 4)
            val ran = CountDownLatch(1)
            val _ = CoroutineScope(Dispatchers.IO).launch { ran.countDown() }
            if (!ran.await(5, TimeUnit.SECONDS)) end("Dispatchers.IO is dead after overflow $round", code = 5)
        }
        end("fine", code = 0)
    }
}

class ColdStackOverflowJvmTest {
    @Test
    fun `a program that logs an overflow at every level keeps its sinks and its dispatcher`() {
        val program = listOf(OverflowingProgram::class.java.name, "$OVERFLOWS")

        val outputs = outputsOf(
            List(PROCESSES) { program },
            heap = "256m",
            limit = 60.seconds,
            withStandardError = false,
            // Standard error may get one at every level: whole ones are 600 MB, which take two cores 20 seconds.
            jvmArgs = listOf("-XX:MaxJavaStackTraceDepth=20"),
        )

        assertEquals(List(PROCESSES) { "fine" }, outputs.map { it?.trimEnd()?.lines()?.last() ?: DID_NOT_END })
    }

    private companion object {
        const val PROCESSES = 4
        const val OVERFLOWS = 12
    }
}
