package com.fromwau.kern.logger

import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Ok
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.atomicfu.atomic
import kotlinx.atomicfu.update
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext

/** A sink gets one call at a time, whatever a call of its own starts or waits for. */
class OneCallAtATimeThreadedTest {
    private val logger = testLogger()
    private val log = logger.tag("app")

    @AfterTest
    fun cleanup() {
        logger.removeAll()
    }

    @Test
    fun `a write and a close that wait for coroutines of their own are left alone`() = runTest {
        val reports = Reports()
        val logger = testLogger(reports)
        val written = atomic(emptyList<String>())
        val closes = atomic(0)
        val sink = object : LogSink {
            override val name = "blocking"
            override fun write(entry: LogEntry, config: SinkConfig): EmptyResult<SinkError> {
                runBlocking { withContext(Dispatchers.Default) { delay(20.milliseconds) } }
                written.value += entry.message
                return Ok(Unit)
            }

            override fun close(): EmptyResult<SinkError> {
                runBlocking { delay(20.milliseconds) }
                val _ = closes.incrementAndGet()
                return Ok(Unit)
            }
        }
        val installed = logger.addOrFail(sink)
        val log = logger.tag("app")

        repeat(5) { log.i { "$it" } }

        assertEquals(Ok(Unit), logger.awaitClosed())
        assertEquals(List(5) { "$it" }, written.value)
        assertEquals(1, closes.value)
        assertEquals(0, installed.health.value.dropped)
        assertEquals(emptyList(), reports)
        logger.removeAll()
    }

    @Test
    fun `sends after one whose child outlives it go one at a time and in order`() = runTest {
        listOf(30, 100, 300).forEach { millis ->
            val sending = atomic(0)
            val mostAtOnce = atomic(0)
            val remote = SendRecorder("child of $millis ms", batch = 1, gather = Duration.ZERO) { call, _ ->
                val now = sending.incrementAndGet()
                mostAtOnce.update { maxOf(it, now) }
                if (call == 1) {
                    val _ = CoroutineScope(currentCoroutineContext()).launch(Dispatchers.Default) {
                        delay(millis.milliseconds)
                    }
                    delay(3.milliseconds)
                } else {
                    delay(20.milliseconds)
                }
                sending.decrementAndGet()
                null
            }
            val installed = logger.addOrFail(remote.sink)

            repeat(60) { log.i { "$it" } }

            assertEquals(Ok(Flushed.FullyWritten), logger.awaitFlushed(20.seconds))
            assertEquals(List(60) { listOf("$it") }, remote.sentMessages)
            assertEquals(1, mostAtOnce.value, "sends at once with a child of $millis ms")
            assertEquals(0, installed.health.value.dropped)
            logger.removeOrFail(remote.sink)
        }
    }
}
