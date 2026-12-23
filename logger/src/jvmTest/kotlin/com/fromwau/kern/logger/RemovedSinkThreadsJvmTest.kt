package com.fromwau.kern.logger

import com.fromwau.kern.test.support.becomesTrue
import com.fromwau.kern.test.support.eventually
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.test.runTest

class RemovedSinkThreadsJvmTest {
    private val logger = testLogger(retireTimeout = 30.seconds)
    private val writesMayReturn = CountDownLatch(1)
    private val configureMayReturn = CountDownLatch(1)

    @AfterTest
    fun cleanup() {
        writesMayReturn.countDown()
        configureMayReturn.countDown()
        logger.removeAll()
    }

    /** The threads inside a sink's worker, whatever they wait for there. */
    private fun workerThreads(): Int = Thread.getAllStackTraces().values.count { stack ->
        stack.any { it.className.startsWith(InstalledSink::class.java.name) }
    }

    @Test
    fun `removed sinks that close while a configure runs do not each hold a thread until it returns`() = runTest {
        val removed = List(50) { index ->
            logger.addOrFail(
                Recorder("sink $index", onWrite = { val _ = writesMayReturn.await(20, TimeUnit.SECONDS) }),
            )
        }
        logger.tag("app").i { "entry" }
        logger.removeAll()
        val configuring = CountDownLatch(1)
        val configure = thread {
            val _ = logger.configure {
                configuring.countDown()
                val _ = configureMayReturn.await(20, TimeUnit.SECONDS)
                it
            }
        }
        assertTrue(configuring.await(5, TimeUnit.SECONDS), "configure never ran its transform")

        writesMayReturn.countDown()

        eventually { removed.all { it.state.value == SinkState.Done.Closed } }
        // One may wait for the configure, to drop every closed sink from draining once it returns.
        val _ = becomesTrue(5.seconds) { workerThreads() <= 1 }
        val held = workerThreads()
        assertTrue(held <= 1, "$held threads held by ${removed.size} closed sinks")
        configureMayReturn.countDown()
        configure.join(5_000)
        eventually { logger.draining.value.isEmpty() }
    }
}
