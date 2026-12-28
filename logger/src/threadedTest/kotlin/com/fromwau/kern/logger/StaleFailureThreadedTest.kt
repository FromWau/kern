package com.fromwau.kern.logger

import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.test.support.eventually
import com.fromwau.kern.test.support.realDelay
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext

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
        installed.awaitCaller()
        release.open()

        assertEquals(Ok(Flushed.FullyWritten), flush.await())
        assertEquals(listOf("entry"), sink.messages)
    }

    @Test
    fun `a flush does not give up when only the sink's own close fails`() = runTest {
        val first = Gate()
        val second = Gate()
        val writes = atomic(0)
        val recorder = Recorder(
            onFailure = SinkFailure.Retry(backoff = 10.minutes),
            onWrite = { if (writes.incrementAndGet() == 1) first.await() else second.await() },
        )
        val closing = object : LogSink by recorder {
            override fun close(): EmptyResult<SinkError> = Err(refused)
        }
        val installed = logger.addOrFail(closing)
        logger.tag("app").i { "held up" }
        eventually { writes.value == 1 }
        // Asks for a close the worker makes once that write returns.
        val _ = logger.awaitClosed(Duration.ZERO)
        eventually { !installed.runner.isWaitedFor }
        logger.tag("app").i { "after" }
        withContext(Dispatchers.Default) {
            val flush = async { logger.awaitFlushed() }
            installed.awaitCaller()

            first.open()
            eventually { installed.health.value.failures == 1L && writes.value == 2 }
            // The flush has had its chance to give up on the close by then.
            realDelay(50.milliseconds)
            second.open()

            assertEquals(Ok(Flushed.FullyWritten), flush.await())
        }
    }

    @Test
    fun `a flush gives up on the first write that began after it`() = runBlocking {
        val installed = logger.addOrFail(sink)
        logger.tag("app").i { "entry" }
        eventually { begun.value == 1 }

        val flush = async { logger.awaitFlushed() }
        installed.awaitCaller()
        release.open()

        val stillQueued = Flushed.StillQueued(mapOf(installed.name to Pending.GaveUp(1, refused)))
        assertEquals(Ok(stillQueued), flush.await())
        assertEquals(2, begun.value)
    }
}
