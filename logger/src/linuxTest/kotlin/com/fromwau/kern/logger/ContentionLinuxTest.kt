@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.logger

import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertSuccess
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.newSingleThreadContext
import kotlinx.coroutines.runBlocking
import platform.linux.RUSAGE_SELF
import platform.linux.getrusage
import platform.linux.rusage

private const val THREADS = 4
private const val CALLS = 5_000

class ContentionLinuxTest {
    /** How often a thread of this process went to sleep by itself. */
    private fun sleeps(): Long = memScoped {
        val usage = alloc<rusage>()
        val _ = getrusage(RUSAGE_SELF, usage.ptr)
        usage.ru_nvcsw
    }

    // Counted rather than timed, so a slow or busy machine does not matter. A queue lock that sleeps as soon as it is
    // taken puts a thread to sleep twice a call on four processors, where this one does so once in five calls.
    @OptIn(DelicateCoroutinesApi::class, ExperimentalCoroutinesApi::class)
    @Test
    fun `many threads that log at once seldom sleep`() {
        val logger = testLogger()
        logger.configure { LoggerConfig(listOf(ConfiguredSink(LogSink("noop") { _, _ -> Ok(Unit) }))) }.assertSuccess()
        val log = logger.tag("app")
        val threads = List(THREADS) { newSingleThreadContext("contention $it") }
        val before = sleeps()

        try {
            runBlocking { threads.map { async(it) { repeat(CALLS) { log.i { "one" } } } }.awaitAll() }

            val perCall = (sleeps() - before).toDouble() / (THREADS * CALLS)
            assertTrue(perCall < 1, "a thread slept $perCall times a call")
        } finally {
            threads.forEach { it.close() }
            logger.removeAll()
        }
    }
}
