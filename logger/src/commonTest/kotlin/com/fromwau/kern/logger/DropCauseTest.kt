package com.fromwau.kern.logger

import com.fromwau.kern.test.support.eventually
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runTest

/** What [SinkHealth.droppedBy] says of entries lost in each way. */
class DropCauseTest {
    private val logger = testLogger()
    private val log = logger.tag("app")

    @AfterTest
    fun cleanup() {
        logger.removeAll()
    }

    private fun assertLost(installed: InstalledSink, vararg lost: Pair<DropCause, Long>) {
        val health = installed.health.value
        assertEquals(mapOf(*lost), health.droppedBy)
        assertEquals(lost.sumOf { it.second }, health.dropped)
    }

    @Test
    fun `nothing lost has no cause`() = runTest {
        val installed = logger.addOrFail(Recorder("fine"))
        log.i { "line" }
        val _ = logger.awaitFlushed()

        assertLost(installed)
    }

    @Test
    fun `a full queue and a close that gives up are told apart`() = runTest {
        val answer = CompletableDeferred<Unit>()
        val remote = SendRecorder(capacity = 2, batch = 1, gather = Duration.ZERO, timeout = 1.minutes) { _, _ ->
            answer.await()
            null
        }
        val installed = logger.addOrFail(remote.sink)
        log.i { "sent" }
        eventually { remote.sent.size == 1 }
        repeat(5) { log.i { "line $it" } }
        assertLost(installed, DropCause.QUEUE_FULL to 3)

        val _ = logger.awaitClosed(Duration.ZERO)

        assertLost(installed, DropCause.QUEUE_FULL to 3, DropCause.CLOSED to 2)
        answer.complete(Unit)
    }

    @Test
    fun `a failure and the backoff after it are one cause`() = runTest {
        val installed = logger.addOrFail(
            Recorder("failing", SinkFailure.Drop(10.minutes), failWith = { _, _ -> refused }),
        )
        repeat(3) { log.i { "line $it" } }
        val _ = logger.awaitFlushed()

        assertLost(installed, DropCause.FAILED to 3)
    }

    @Test
    fun `entries the sink rejects are told apart from a failure`() = runTest {
        val rejected = SinkError.Rejected(Thrown(IllegalStateException("no")))
        val installed = logger.addOrFail(
            Recorder("picky", failWith = { _, entry -> rejected.takeIf { entry.message.startsWith("line") } }),
        )
        repeat(2) { log.i { "line $it" } }
        val _ = logger.awaitFlushed()

        assertLost(installed, DropCause.REJECTED to 2)
    }

    @Test
    fun `a removed sink that still fails gives up as a close does`() = runTest {
        val sink = Recorder("failing", SinkFailure.Retry(10.minutes), failWith = { _, _ -> refused })
        val installed = logger.addOrFail(sink)
        repeat(2) { log.i { "line $it" } }
        eventually { sink.attempts >= 1 }

        logger.removeOrFail(sink)

        eventually { installed.state.value is SinkState.Done }
        assertLost(installed, DropCause.CLOSED to 2)
    }

    @Test
    fun `what a sink lost by itself and a transform that throws are other causes`() = runTest {
        val installed = logger.addOrFail(Recorder("app"), transform = { entry ->
            if (entry.message == "bad") error("cannot") else entry
        })
        installed.lose(3)
        log.i { "bad" }
        val _ = logger.awaitFlushed()

        assertLost(installed, DropCause.OTHER to 4)
    }
}
