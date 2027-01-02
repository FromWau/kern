package com.fromwau.kern.logger

import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertSuccess
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.system.exitProcess
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds

class WakeStackOverflowJvmTest {
    @Test
    fun `an entry logged after the stack overflowed in a log call is written without a flush`() {
        // Whether one overflow meets the wrong place is chance, which so many programs hardly all have.
        val programs = List(8) { listOf(WakeOverflowProgram::class.java.name) }

        val outputs = outputsOf(programs, heap = "256m", limit = 60.seconds, withStandardError = false)

        assertEquals(List(programs.size) { "fine\n" }, outputs.map { it?.withoutNoRoomWarnings() })
    }
}

/** Logs at every depth until the stack is full, then once more with room and nothing after, with ever new stacks. */
internal object WakeOverflowProgram {
    private const val ROUNDS = 60
    private const val LAST = "after"

    private class Waiting : LogSink {
        override val name = "waiting"

        val hasLast = CountDownLatch(1)

        override fun write(entry: LogEntry, config: SinkConfig): EmptyResult<SinkError> {
            if (entry.message == LAST) hasLast.countDown()
            return Ok(Unit)
        }
    }

    private fun logUntilFull(log: TaggedLogger): Int {
        log.i { "deep" }
        return logUntilFull(log) + 1
    }

    private fun isLastWritten(round: Int): Boolean {
        val sink = Waiting()
        val logger = Logger()
        logger.configure { LoggerConfig(listOf(ConfiguredSink(sink))) }.assertSuccess()
        val log = logger.tag("app")
        val deep = Thread(
            null,
            {
                try {
                    val _ = logUntilFull(log)
                } catch (_: StackOverflowError) {
                }
            },
            "deep",
            200_000L + round * 97L,
        )
        deep.start()
        deep.join(20_000)
        thread { log.e { LAST } }.join(20_000)
        return sink.hasLast.await(2, TimeUnit.SECONDS)
    }

    @JvmStatic
    fun main(args: Array<String>) {
        val missed = (0 until ROUNDS).firstOrNull { !isLastWritten(it) }
        println(if (missed == null) "fine" else "the last entry stayed queued after overflow $missed")
        exitProcess(0)
    }
}
