package com.fromwau.kern.logger

import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.errorOrNull
import com.fromwau.kern.test.support.eventually
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield

/** What a blocking flush or close says of a suspending sink where no thread can wait for a send: it starts none. */
class WebSendTest {
    private val logger = testLogger()
    private val log = logger.tag("app")

    @AfterTest
    fun cleanup() {
        logger.removeAll()
    }

    private fun stillQueued(pending: Pending) = Ok(Flushed.StillQueued(mapOf("remote" to pending)))

    private fun closeFailed(vararg errors: SinkError): EmptyResult<CloseError> =
        Err(CloseError.Failed(mapOf("remote" to errors.toList())))

    @Test
    fun `a flush and a close start no send and leave it to the worker`() = runTest {
        val remote = SendRecorder()
        val installed = logger.addOrFail(remote.sink)
        val plain = Recorder("plain")
        val _ = logger.addOrFail(plain)
        (1..2).forEach { log.i { "$it" } }

        assertEquals<Any>(stillQueued(Pending.TimedOut(2)), logger.flush())
        assertEquals(closeFailed(SinkError.TimedOut(2)), logger.close())
        assertEquals(closeFailed(SinkError.TimedOut(2)), installed.close())

        assertEquals(0, remote.sent.size)
        assertEquals(listOf("1", "2"), plain.messages)
        assertEquals(Ok(Flushed.FullyWritten), logger.awaitFlushed())
        assertEquals(listOf("1", "2"), remote.landed)
    }

    @Test
    fun `a flush does not wait for a send that gives way again and again`() = runTest {
        var isOver = false
        val remote = SendRecorder(onSend = { _, _ ->
            while (!isOver) yield()
            null
        })
        val _ = logger.addOrFail(remote.sink)
        log.i { "one" }

        assertEquals<Any>(stillQueued(Pending.TimedOut(1)), logger.flush())
        assertEquals<Any>(stillQueued(Pending.TimedOut(1)), logger.flush())
        isOver = true

        eventually { remote.landed == listOf("one") }
    }

    @Test
    fun `a send that throws or logs reaches the other sinks and never the caller`() = runTest {
        val other = Recorder("other")
        val remote = SendRecorder(onSend = { _, _ ->
            log.i { "sending" }
            error("no route")
        })
        val _ = logger.addOrFail(remote.sink)
        val _ = logger.addOrFail(other)
        log.i { "one" }

        val flushed = logger.awaitFlushed()

        assertEquals(1, assertIs<FlushError.Lost>(flushed.errorOrNull()).lost["remote"]?.count)
        eventually { other.entries.any { it.throwable?.message == "no route" } }
        assertEquals(1, other.messages.count { it == "sending" })
        assertEquals(listOf(listOf("one")), remote.sentMessages)
    }

    @Test
    fun `a close whose send ends in time leaves nothing to drop`() = runTest {
        val remote = SendRecorder(onSend = { _, _ -> null.also { delay(10.milliseconds) } })
        val installed = logger.addOrFail(remote.sink)
        log.i { "one" }

        assertEquals(closeFailed(SinkError.TimedOut(1)), logger.close())
        eventually { remote.landed == listOf("one") && installed.queued == 0 }

        assertEquals<Any>(Ok(Unit), logger.close())
        assertEquals(1, remote.sent.size)
        assertEquals(0L, installed.health.value.dropped)
    }
}
