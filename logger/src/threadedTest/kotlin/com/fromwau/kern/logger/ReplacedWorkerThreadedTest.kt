package com.fromwau.kern.logger

import com.fromwau.kern.test.support.eventually
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest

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
}
