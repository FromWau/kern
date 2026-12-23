package com.fromwau.kern.logger

import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.test.support.eventually
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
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

/** What a flush or close has a suspending sink do before it returns, where no thread can wait for the rest. */
class WebSendTest {
    private val logger = testLogger()
    private val log = logger.tag("app")

    @AfterTest
    fun cleanup() {
        logger.removeAll()
    }

    private fun stillQueued(pending: Pending) = Ok(Flushed.StillQueued(mapOf("remote" to pending)))

    private fun closeFailed(vararg errors: SinkError): EmptyResult<CloseError> =
        Err(CloseError(mapOf("remote" to errors.toList())))

    @Test
    fun `a send has begun when flush returns`() {
        val remote = SendRecorder(onSend = { _, _ -> awaitCancellation() })
        val _ = logger.addOrFail(remote.sink)
        (1..2).forEach { log.i { "$it" } }

        assertEquals<Any>(stillQueued(Pending.TimedOut(2)), logger.flush())

        assertEquals(listOf(listOf("1", "2")), remote.sentMessages)
    }

    @Test
    fun `a send has begun when close returns`() {
        val remote = SendRecorder(onSend = { _, _ -> awaitCancellation() })
        val _ = logger.addOrFail(remote.sink)
        (1..2).forEach { log.i { "$it" } }

        assertEquals(closeFailed(SinkError.TimedOut(2)), logger.close())

        assertEquals(listOf(listOf("1", "2")), remote.sentMessages)
    }

    @Test
    fun `a send has begun when the close of its sink alone returns`() {
        val remote = SendRecorder(onSend = { _, _ -> awaitCancellation() })
        val installed = logger.addOrFail(remote.sink)
        log.i { "one" }

        assertEquals(closeFailed(SinkError.TimedOut(1)), installed.close())

        assertEquals(listOf(listOf("one")), remote.sentMessages)
    }

    @Test
    fun `a send begins though the flush or close has no time`() {
        val flushed = SendRecorder("flushed", onSend = { _, _ -> awaitCancellation() })
        val closed = SendRecorder("closed", onSend = { _, _ -> awaitCancellation() })
        val _ = logger.addOrFail(flushed.sink)
        log.i { "one" }
        val _ = logger.flush(Duration.ZERO)
        val _ = logger.addOrFail(closed.sink)
        log.i { "two" }
        val _ = logger.close(Duration.ZERO)

        assertEquals(listOf(listOf("one")), flushed.sentMessages)
        assertEquals(listOf(listOf("two")), closed.sentMessages)
    }

    @Test
    fun `no further send begins once the time of a flush is over`() {
        val remote = SendRecorder(
            batch = 1,
            onSend = { _, _ ->
                val until = TimeSource.Monotonic.markNow() + 40.milliseconds
                while (until.hasNotPassedNow()) continue
                null
            },
        )
        val _ = logger.addOrFail(remote.sink)
        (1..3).forEach { log.i { "$it" } }

        val _ = logger.flush(20.milliseconds)

        assertEquals(listOf(listOf("1")), remote.sentMessages)
    }

    @Test
    fun `sends that never wait write the whole queue before flush and close return`() {
        val remote = SendRecorder(batch = 2)
        val _ = logger.addOrFail(remote.sink)

        (1..5).forEach { log.i { "$it" } }
        assertEquals<Any>(Ok(Flushed.FullyWritten), logger.flush())
        assertEquals(listOf(listOf("1", "2"), listOf("3", "4"), listOf("5")), remote.sentMessages)

        log.i { "6" }
        assertEquals<Any>(Ok(Unit), logger.close())
        assertEquals("6", remote.landed.last())
    }

    @Test
    fun `a flush begins the first of several batches and the others follow in order`() = runTest {
        val remote = SendRecorder(batch = 2, onSend = { _, _ -> null.also { delay(10.milliseconds) } })
        val _ = logger.addOrFail(remote.sink)
        (1..5).forEach { log.i { "$it" } }

        assertEquals<Any>(stillQueued(Pending.TimedOut(5)), logger.flush())
        assertEquals(listOf(listOf("1", "2")), remote.sentMessages)

        eventually { remote.landed.size == 5 }
        assertEquals(listOf(listOf("1", "2"), listOf("3", "4"), listOf("5")), remote.sentMessages)
    }

    @Test
    fun `a flush during a send begins no second one beside it`() = runTest {
        val goOn = CompletableDeferred<Unit>()
        val remote = SendRecorder(onSend = { _, _ -> null.also { goOn.await() } })
        val _ = logger.addOrFail(remote.sink)
        log.i { "one" }
        val _ = logger.flush()
        log.i { "two" }

        assertEquals<Any>(stillQueued(Pending.TimedOut(2)), logger.flush())
        assertEquals(listOf(listOf("one")), remote.sentMessages)

        val _ = goOn.complete(Unit)
        eventually { remote.landed == listOf("one", "two") }
        assertEquals(2, remote.sent.size)
    }

    @Test
    fun `a flush right after a send ended begins the next one`() = runTest {
        var flushed: Any? = null
        var begunByFlush = 0
        lateinit var remote: SendRecorder
        remote = SendRecorder(onSend = { call, _ ->
            delay(1.milliseconds)
            if (call == 1) {
                log.i { "from the send itself" }
                val _ = CoroutineScope(Dispatchers.Default).launch {
                    log.i { "two" }
                    flushed = logger.flush()
                    begunByFlush = remote.sent.size
                }
            }
            null
        })
        val _ = logger.addOrFail(remote.sink)
        log.i { "one" }
        val _ = logger.flush()

        eventually { remote.landed == listOf("one", "two") }
        assertEquals<Any?>(stillQueued(Pending.TimedOut(1)), flushed)
        assertEquals(2, begunByFlush)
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
    fun `a flush cuts a retry backoff short and has the send begun again`() = runTest {
        val remote = SendRecorder(
            onFailure = SinkFailure.Retry(1.minutes),
            onSend = { call, _ -> if (call == 1) refused else awaitCancellation() },
        )
        val installed = logger.addOrFail(remote.sink)
        log.i { "one" }

        assertEquals<Any>(stillQueued(Pending.GaveUp(1, refused)), logger.flush())
        assertEquals(1, remote.sent.size)
        eventually { installed.isAsleep }
        log.i { "two" }

        assertEquals<Any>(stillQueued(Pending.TimedOut(2)), logger.flush())
        assertEquals(listOf(listOf("one"), listOf("one")), remote.sentMessages)
    }

    @Test
    fun `a flush tries a send that fails at once under Retry without a backoff only once`() {
        var isFailing = true
        val remote = SendRecorder(
            onFailure = SinkFailure.Retry(Duration.ZERO),
            onSend = { _, _ -> refused.takeIf { isFailing } },
        )
        val _ = logger.addOrFail(remote.sink)
        log.i { "one" }

        assertEquals<Any>(stillQueued(Pending.GaveUp(1, refused)), logger.flush())
        assertEquals(1, remote.sent.size)

        isFailing = false
        assertEquals<Any>(Ok(Flushed.FullyWritten), logger.flush())
        assertEquals(listOf("one"), remote.landed)
    }

    @Test
    fun `a send that fails at once under Drop is reported as lost`() {
        val remote = SendRecorder(onSend = { _, _ -> refused })
        val _ = logger.addOrFail(remote.sink)

        log.i { "one" }
        assertEquals<Any>(Err(FlushError.Lost(mapOf("remote" to 1L), emptyMap())), logger.flush())

        log.i { "two" }
        // The warning about the first goes out with the second, and is no entry of its own.
        assertEquals(closeFailed(SinkError.Lost(2)), logger.close())
    }

    @Test
    fun `a removed sink still draining has its send begun`() {
        val remote = SendRecorder(onSend = { _, _ -> awaitCancellation() })
        val _ = logger.addOrFail(remote.sink)
        log.i { "last" }
        logger.removeOrFail(remote.sink)

        assertEquals<Any>(stillQueued(Pending.TimedOut(1)), logger.flush())

        assertEquals(listOf(listOf("last")), remote.sentMessages)
    }

    @Test
    fun `entries held until now are handed over`() {
        val remote = SendRecorder(onSend = { _, _ -> awaitCancellation() })
        logger.holdUntilConfigured()
        log.i { "held" }
        val _ = logger.addOrFail(remote.sink)
        logger.holdUntilConfigured()
        log.i { "too" }

        val _ = logger.close()

        assertEquals("too", remote.sentMessages.single().last())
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

        val flushed = logger.flush()

        assertEquals<Any>(Err(FlushError.Lost(mapOf("remote" to 1L), emptyMap())), flushed)
        eventually { other.entries.any { it.throwable?.message == "no route" } }
        assertEquals(1, other.messages.count { it == "sending" })
        assertEquals(listOf(listOf("one")), remote.sentMessages)
    }

    @Test
    fun `a flush from inside a send begins those of other sinks alone`() {
        val flushes = mutableListOf<Any>()
        val other = SendRecorder("other", onSend = { _, _ ->
            flushes += logger.flush()
            awaitCancellation()
        })
        val remote = SendRecorder(onSend = { _, _ ->
            flushes += logger.flush()
            awaitCancellation()
        })
        val _ = logger.addOrFail(remote.sink)
        val _ = logger.addOrFail(other.sink)
        log.i { "one" }

        val _ = logger.flush()

        assertEquals(listOf(listOf("one")), remote.sentMessages)
        assertEquals(listOf(listOf("one")), other.sentMessages)
        val bothQueued = Ok(
            Flushed.StillQueued(mapOf("remote" to Pending.TimedOut(1), "other" to Pending.TimedOut(1))),
        )
        assertEquals(listOf<Any>(bothQueued, bothQueued), flushes)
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
