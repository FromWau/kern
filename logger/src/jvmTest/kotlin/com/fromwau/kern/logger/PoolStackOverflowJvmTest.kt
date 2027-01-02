package com.fromwau.kern.logger

import com.fromwau.kern.result.assertSuccess
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.system.exitProcess
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

/** Has one log call after the other overflow as it wakes its sink, and prints whether the app and the logger go on. */
internal object LogOverflowProgram {
    const val FINE = "fine"
    const val BROKEN = "Dispatchers.IO runs nothing any more"
    private const val SILENT = "a sink writes nothing any more"

    private const val OVERFLOWS = 1_000

    /** From where a log call has no room to begin to where all of it fits. */
    private const val DEPTHS = 500

    /** As many as move the calls by a whole frame of [fill]. */
    private const val SHIFTS = 16

    @JvmField
    var logAt = 0

    private fun fill(log: TaggedLogger): Int {
        val fromInnermost = try {
            fill(log) + 1
        } catch (_: StackOverflowError) {
            0
        }
        if (fromInnermost == logAt) {
            try {
                log.i { "deep" }
            } catch (_: StackOverflowError) {
            }
        }
        return fromInnermost
    }

    /** Has the frames of [fill] end elsewhere, as they are all of one size. */
    private fun shifted(shifts: Int, log: TaggedLogger, unused: Long): Long =
        if (shifts == 0) fill(log).toLong() else shifted(shifts - 1, log, unused + 1) + unused

    private fun isPoolFine(): Boolean {
        val hasRun = CountDownLatch(1)
        // Of its own, as a dispatch to a broken pool may not return either.
        thread(isDaemon = true) {
            runBlocking { withContext(Dispatchers.IO) { hasRun.countDown() } }
        }
        return hasRun.await(5, TimeUnit.SECONDS)
    }

    @JvmStatic
    fun main(args: Array<String>) {
        val terms = when (args.single()) {
            "shared" -> SinkTerms(dispatchers = { Dispatchers.IO.limitedParallelism(1) })
            else -> SinkTerms()
        }
        // Loads all that is needed below.
        check(isPoolFine())
        var isSilent = false
        val isFine = (0 until OVERFLOWS).all { round ->
            val sink = Recorder()
            val logger = Logger()
            logger.configureOn(terms) { LoggerConfig(listOf(ConfiguredSink(sink)), onReport = {}) }.assertSuccess()
            val log = logger.tag("app")
            log.i { "loads the rest" }
            val _ = logger.flush(5.seconds)
            // Meets every depth once before any for the second time.
            logAt = round * 37 % DEPTHS
            val deep = Thread(null, { val _ = shifted(round % SHIFTS, log, 1) }, "deep", 300_000L)
            deep.isDaemon = true
            deep.start()
            deep.join(5_000)
            isPoolFine().also { isFine ->
                if (!isFine) return@also
                log.i { "after" }
                val _ = logger.flush(5.seconds)
                if (sink.messages.last() != "after") isSilent = true
            }
        }
        println(if (!isFine) BROKEN else if (isSilent) SILENT else FINE)
        exitProcess(0)
    }
}

/**
 * Why a sink's worker has threads of the logger's own rather than some of `Dispatchers.IO`. A log call that overflows
 * inside that pool leaves a gap in its queue, which the pool's threads then wait at for ever.
 */
class PoolStackOverflowJvmTest {
    private fun outputsOf(pool: String): List<String> =
        outputsOf(
            List(PROGRAMS) { listOf(LogOverflowProgram::class.java.name, pool) },
            heap = "64m",
            limit = 90.seconds,
            withStandardError = false,
            // Compiled code has nearly all of a dispatch in one frame, so that few overflows end inside it.
            jvmArgs = listOf("-Xint"),
        ).map { it?.withoutNoRoomWarnings()?.trim() ?: DID_NOT_END }

    @Test
    fun `log calls that overflow leave the coroutines of the app and the sink running`() =
        assertEquals(List(PROGRAMS) { LogOverflowProgram.FINE }, outputsOf("own"))

    // Fails once the coroutine library can take it, and then the logger needs no threads of its own for this.
    @Test
    fun `the same log calls would stop the app if the sinks shared its IO pool`() =
        assertContains(outputsOf("shared"), LogOverflowProgram.BROKEN)

    private companion object {
        const val PROGRAMS = 2
    }
}
