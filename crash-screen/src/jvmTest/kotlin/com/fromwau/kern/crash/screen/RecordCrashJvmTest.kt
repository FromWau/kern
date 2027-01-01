package com.fromwau.kern.crash.screen

import com.fromwau.kern.dirs.AppId
import com.fromwau.kern.fs.deleteRecursively
import com.fromwau.kern.fs.test.scratchDir
import com.fromwau.kern.logger.ConfiguredSink
import com.fromwau.kern.logger.Log
import com.fromwau.kern.logger.LogSink
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertSuccess
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime

class RecordCrashJvmTest {
    private val scratch = scratchDir()
    private val store = FileReportStore(scratch)
    private val app = CrashApp(AppId("com", "fromwau", "echo"), ownPackage = "com.fromwau.echo")

    @AfterTest
    fun cleanUp() {
        scratch.deleteRecursively().assertSuccess()
    }

    /** What [recordCrash] answers in the handler of a thread that [crash] ends. */
    private fun recordedFrom(crash: () -> Unit): RecordedCrash {
        val recorded = AtomicReference<RecordedCrash?>()
        val thread = Thread(crash, "crashing")
        thread.setUncaughtExceptionHandler { _, thrown -> recorded.set(recordCrash(store) { app.reportOf(thrown) }) }
        thread.start()
        thread.join(JOIN_MILLIS)
        return assertNotNull(recorded.get())
    }

    @Test
    fun `a stack overflow is recorded`() {
        fun deeper(depth: Int): Int = deeper(depth + 1) + 1

        assertTrue(recordedFrom { val _ = deeper(0) }.isSaved)
        assertEquals("StackOverflowError", store.load()?.type?.substringAfterLast('.'))
    }

    @Test
    fun `an OutOfMemoryError is recorded`() {
        assertTrue(recordedFrom { throw OutOfMemoryError("Java heap space") }.isSaved)
        assertEquals("OutOfMemoryError", store.load()?.type?.substringAfterLast('.'))
    }

    @Test
    fun `an interrupted thread records its crash and stays interrupted`() {
        Thread.currentThread().interrupt()
        val crash = recordCrash(store) { someReport() }
        val isInterrupted = Thread.interrupted()

        assertTrue(crash.isSaved)
        assertTrue(isInterrupted)
        assertEquals(someReport(), store.load())
    }

    @Test
    fun `a log sink that hangs holds the report up for about a second`() {
        val writing = CountDownLatch(1)
        val release = CountDownLatch(1)
        val hanging = LogSink("hanging") { _, _ ->
            writing.countDown()
            release.await()
            Ok(Unit)
        }
        Log.configure { it.copy(sinks = it.sinks + ConfiguredSink(hanging)) }.assertSuccess()
        try {
            Log.tag("test").e { "stuck" }
            assertTrue(writing.await(JOIN_MILLIS, TimeUnit.MILLISECONDS))

            val took = measureTime { assertTrue(recordCrash(store) { someReport() }.isSaved) }

            assertTrue(took < 5.seconds, "took $took")
            assertEquals(someReport(), store.load())
        } finally {
            release.countDown()
            Log.configure { config -> config.copy(sinks = config.sinks.filter { it.sink !== hanging }) }
                .assertSuccess()
        }
    }

    private companion object {
        const val JOIN_MILLIS = 20_000L
    }
}
