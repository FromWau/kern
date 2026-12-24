@file:OptIn(ExperimentalAtomicApi::class)

package com.fromwau.kern.logger

import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Ok
import com.fromwau.kern.test.support.eventually
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.coroutines.CoroutineContext
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.atomicfu.atomic
import kotlinx.atomicfu.update
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext

/** Several calls that each put a new worker in a sleeping one's place leave one that hears every later wake. */
class ReplacedWorkerThreadedTest {
    private val logger = testLogger()
    private val log = logger.tag("app")

    @AfterTest
    fun cleanup() {
        logger.failAt = null
        logger.removeAll()
    }

    @OptIn(DelicateCoroutinesApi::class)
    @Test
    fun `a flush that replaces the worker while another does leaves one that is woken`() = runTest {
        val isRefusing = atomic(true)
        val sink = Recorder(
            onFailure = SinkFailure.Retry(backoff = 10.minutes),
            failWith = { _, _ -> if (isRefusing.value) refused else null },
        )
        val installed = logger.addOrFail(sink)
        log.i { "retried" }
        eventually { installed.isAsleep && installed.health.value.failures == 1L }
        isRefusing.value = false
        val isFirst = atomic(true)
        logger.failAt = { step ->
            if (step == Logger.Step.REPLACING && isFirst.compareAndSet(expect = true, update = false)) {
                // Another flush meanwhile, which gets through here only where nothing keeps it out.
                val passed = Gate()
                val _ = GlobalScope.launch(Dispatchers.Default) {
                    val _ = installed.beginWait()
                    passed.open()
                }
                passed.await(300.milliseconds)
            }
        }

        val _ = installed.beginWait()
        eventually { sink.messages == listOf("retried") && installed.isAsleep }
        log.i { "after" }

        eventually { "after" in sink.messages }
        assertEquals(listOf("retried", "after"), sink.messages)
    }

    @Test
    fun `a worker goes on after a failure though no delay ends any more`() = runTest {
        val isDeaf = atomic(false)
        logger.workerDispatcher = {
            val behind = sinkDispatcher()
            object : CoroutineDispatcher() {
                override fun dispatch(context: CoroutineContext, block: Runnable) {
                    if (!isDeaf.value) behind.dispatch(context, block)
                }
            }
        }
        val sink = Recorder()
        val _ = logger.addOrFail(sink)
        val isFirst = atomic(true)
        logger.failAt = { step ->
            if (step == Logger.Step.WRITING && isFirst.compareAndSet(expect = true, update = false)) {
                // Queued before the failure, so no call after it puts another worker in place.
                log.i { "after" }
                isDeaf.value = true
                error("no room")
            }
        }

        log.i { "lost" }

        eventually { "after" in sink.messages }
    }

    @Test
    fun `a write that takes its time is not taken for a worker that stopped`() = runTest {
        val writing = atomic(0)
        val mostAtOnce = atomic(0)
        val isOpen = Gate()
        val sink = Recorder(
            onWrite = {
                mostAtOnce.value = maxOf(mostAtOnce.value, writing.incrementAndGet())
                isOpen.await(5.seconds)
                writing.decrementAndGet()
            },
        )
        val installed = logger.addOrFail(sink)
        log.i { "first" }
        eventually { writing.value == 1 }

        logger.isMendDue.store(true)
        log.i { "second" }
        val _ = installed.beginWait()
        val _ = logger.awaitFlushed(50.milliseconds)
        isOpen.open()

        eventually { sink.messages == listOf("first", "second") }
        assertEquals(1, mostAtOnce.value)
        assertEquals(0, installed.health.value.dropped)
    }

    @Test
    fun `a write and a close that wait for coroutines of their own are left alone`() = runTest {
        val reports = mutableListOf<String>()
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
            assertFalse(logger.isMendDue.load())
            logger.removeOrFail(remote.sink)
        }
    }
}
