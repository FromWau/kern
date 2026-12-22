package com.fromwau.kern.logger

import com.fromwau.kern.result.Ok
import com.fromwau.kern.test.support.eventually
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.minutes
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking

/** A write that began before a flush says nothing about whether the sink works by then. */
class StaleFailureThreadedTest {
    private val logger = testLogger()

    // What each write goes by, read as it begins.
    private val isDiskFull = atomic(true)
    private val begun = atomic(0)
    private val release = Gate()

    private val sink = Recorder(
        onFailure = SinkFailure.Retry(backoff = 10.minutes),
        failWith = { _, _ ->
            val refuses = isDiskFull.value
            begun.incrementAndGet()
            release.await()
            if (refuses) refused else null
        },
    )

    @AfterTest
    fun cleanup() {
        release.open()
        logger.removeAll()
    }

    @Test
    fun `a flush does not give up on a write that began before it`() = runBlocking {
        val installed = logger.addOrFail(sink)
        logger.tag("app").i { "entry" }
        eventually { begun.value == 1 }
        isDiskFull.value = false

        val flush = async { logger.awaitFlushed() }
        eventually { installed.isWaitedFor }
        release.open()

        assertEquals(Ok(Flushed.FullyWritten), flush.await())
        assertEquals(listOf("entry"), sink.messages)
    }

    @Test
    fun `a flush gives up on the first write that began after it`() = runBlocking {
        val installed = logger.addOrFail(sink)
        logger.tag("app").i { "entry" }
        eventually { begun.value == 1 }

        val flush = async { logger.awaitFlushed() }
        eventually { installed.isWaitedFor }
        release.open()

        val stillQueued = Flushed.StillQueued(mapOf(installed.name to Pending.GaveUp(1, refused)))
        assertEquals(Ok(stillQueued), flush.await())
        assertEquals(2, begun.value)
    }
}
