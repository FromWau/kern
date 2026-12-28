package com.fromwau.kern.logger

import com.fromwau.kern.result.Ok
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest

/** What a flush gets out of a web page that may be about to close, where nothing runs after it returns. */
class PageHideWebTest {
    private val logger = testLogger()
    private val log = logger.tag("app")
    private var isLeaving = false
    private val beacons = mutableListOf<String>()

    /** Hands entries over at once while the page closes, as `navigator.sendBeacon` does, and otherwise waits. */
    private val sink = SuspendingSink("remote", gather = Duration.ZERO) { entries, _ ->
        if (!isLeaving) awaitCancellation()
        beacons += entries.filter { it.level >= LogLevel.INFO }.map { it.message }
        Ok(Unit)
    }

    @AfterTest
    fun cleanup() {
        logger.removeAll()
    }

    @Test
    fun `a flush brings the whole queue in order to a send that does not wait`() = runTest {
        val _ = logger.addOrFail(sink)
        val lines = (1..600).map { "line $it" }
        lines.forEach { line ->
            log.i { line }
            log.d { "detail" }
        }
        log.wtf { "crash" }

        isLeaving = true
        val flushed = logger.flush()
        isLeaving = false

        assertEquals(lines + "crash", beacons.toList())
        assertEquals<Any>(Ok(Flushed.FullyWritten), flushed)
    }
}
