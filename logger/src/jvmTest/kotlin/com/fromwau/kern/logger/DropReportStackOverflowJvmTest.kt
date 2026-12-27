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

class DropReportStackOverflowJvmTest {
    @Test
    fun `a sink whose first drop met a full stack is reported with the next log call`() {
        // Whether one overflow meets the wrong place is chance, which so many programs hardly all have.
        val programs = List(8) { listOf(DropOverflowProgram::class.java.name) }

        val outputs = outputsOf(programs, heap = "256m", limit = 60.seconds, withStandardError = false)

        assertEquals(List(programs.size) { "fine\n" }, outputs)
    }
}

/** Has a sink drop for the first time on a nearly full stack, then once more with room, with ever new stacks. */
internal object DropOverflowProgram {
    private const val ROUNDS = 60

    private class Hanging : LogSink {
        override val name = "hanging"
        override val capacity = 1
        override val drop = DropPolicy.Oldest

        val hangs = CountDownLatch(1)
        val goOn = CountDownLatch(1)

        override fun write(entry: LogEntry, config: SinkConfig): EmptyResult<SinkError> {
            hangs.countDown()
            goOn.await()
            return Ok(Unit)
        }
    }

    /** Logs at every depth from where the logger finds too little room, so that no earlier drop is reported. */
    private fun logWithoutRoom(log: TaggedLogger): Int {
        val hasRoom = try {
            requireStackRoom()
            true
        } catch (_: StackOverflowError) {
            false
        }
        if (!hasRoom) log.i { "deep" }
        return logWithoutRoom(log) + 1
    }

    private fun isReported(round: Int): Boolean {
        val sink = Hanging()
        val logger = Logger()
        val reported = CountDownLatch(1)
        logger.reportFailuresTo { reported.countDown() }
        logger.configure { LoggerConfig(listOf(ConfiguredSink(sink))) }.assertSuccess()
        val log = logger.tag("app")
        log.i { "hangs" }
        check(sink.hangs.await(10, TimeUnit.SECONDS)) { "nothing is written" }
        log.i { "fills" }
        val deep = Thread(
            null,
            {
                try {
                    val _ = logWithoutRoom(log)
                } catch (_: StackOverflowError) {
                }
            },
            "deep",
            200_000L + round * 97L,
        )
        deep.start()
        deep.join(20_000)
        thread { log.i { "drops with room" } }.join(20_000)
        return reported.await(2, TimeUnit.SECONDS).also { sink.goOn.countDown() }
    }

    @JvmStatic
    fun main(args: Array<String>) {
        val missed = (0 until ROUNDS).firstOrNull { !isReported(it) }
        println(if (missed == null) "fine" else "no drop was reported after overflow $missed")
        exitProcess(0)
    }
}
