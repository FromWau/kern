package com.fromwau.kern.crash.screen

import com.fromwau.kern.logger.Log
import com.fromwau.kern.logger.LogSink
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Ok
import com.fromwau.kern.test.support.javaCommand
import com.fromwau.kern.test.support.runToEnd
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.reflect.KClass
import kotlin.system.exitProcess
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime

class RecordCrashJvmTest {
    private val scratch = scratchFolder()
    private val store = FileReportStore(scratch.toKernPath())
    private val thrown = IllegalStateException("no track")

    @AfterTest
    fun cleanUp() {
        assertTrue(scratch.deleteRecursively())
    }

    /** What [recordCrash] answers in the handler of a thread that [crash] ends. */
    private fun recordedFrom(crash: () -> Unit): RecordedCrash {
        val recorded = AtomicReference<RecordedCrash?>()
        val thread = Thread(crash, "crashing")
        thread.setUncaughtExceptionHandler { _, thrown -> recorded.set(someApp().recordCrash(store, thrown)) }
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
    fun `a crash that ran out of memory is recorded`() {
        assertEquals(listOf("saved"), lastLineOf(FilledByCrashProgram::class))
        val report = assertNotNull(store.load())
        assertEquals("OutOfMemoryError", report.type.substringAfterLast('.'))
        assertNotNull(report.crashedAt)
    }

    @Test
    fun `nothing escapes and the app is named while the heap stays full`() {
        assertEquals(listOf("fine"), lastLineOf(FullHeapProgram::class))
    }

    private fun lastLineOf(program: KClass<*>): List<String> {
        val jvmArgs = listOf("-Xmx48m", "-XX:+UseSerialGC")
        val ended = runToEnd(javaCommand(program, scratch.path, jvmArgs = jvmArgs))
        return ended.output.lines().filter { it.isNotBlank() }.takeLast(1)
    }

    @Test
    fun `a crash inside the write of a sink is recorded`() {
        val recorded = AtomicReference<RecordedCrash?>()
        val crashing = LogSink("crashing") { _, _ ->
            recorded.set(someApp().recordCrash(store, thrown))
            Ok(Unit)
        }
        withSink(crashing) {
            Log.tag("test").e { "crash" }
            val _ = Log.flush(JOIN_MILLIS.milliseconds)

            assertTrue(assertNotNull(recorded.get()).isSaved)
            assertEquals("no track", store.load()?.message)
        }
    }

    @Test
    fun `an interrupted thread records its crash and stays interrupted`() {
        Thread.currentThread().interrupt()
        val crash = someApp().recordCrash(store, thrown)
        val isInterrupted = Thread.interrupted()

        assertTrue(crash.isSaved)
        assertTrue(isInterrupted)
        assertEquals("no track", store.load()?.message)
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
        withSink(hanging) {
            try {
                Log.tag("test").e { "stuck" }
                assertTrue(writing.await(JOIN_MILLIS, TimeUnit.MILLISECONDS))

                val took = measureTime { assertTrue(someApp().recordCrash(store, thrown).isSaved) }

                assertTrue(took < 3.seconds, "took $took")
                val report = assertNotNull(store.load())
                assertEquals("no track", report.message)
                // The flush waits a second for the sink, and the time is from before it.
                val ago = Clock.System.now() - assertNotNull(report.crashedAt)
                assertTrue(ago >= 900.milliseconds, "the time was taken $ago ago")
            } finally {
                release.countDown()
            }
        }
    }

    private companion object {
        const val JOIN_MILLIS = 20_000L
    }
}

/** Fills the heap on a thread of its own, whose handler records that crash in the folder given. */
internal object FilledByCrashProgram {
    @JvmStatic
    fun main(args: Array<String>) {
        val store = FileReportStore(Path(args.single()))
        val app = someApp()
        val filling = Thread {
            val held = mutableListOf<ByteArray>()
            while (true) held += ByteArray(65_536)
        }
        filling.setUncaughtExceptionHandler { _, thrown ->
            println(if (app.recordCrash(store, thrown).isSaved) "saved" else "not saved")
        }
        filling.start()
        filling.join()
        exitProcess(0)
    }
}

/** Records crashes while the heap is full but for a little, more of it each time, so memory runs out at many places. */
internal object FullHeapProgram {
    private const val ROUNDS = 16
    private const val FREED_PER_ROUND = 8

    // Made beforehand, so that nothing but the recording needs memory.
    private val held = arrayOfNulls<ByteArray>(200_000)
    private val sizes = intArrayOf(65_536, 4_096, 256)
    private var size = 0

    private fun fill() {
        for (bytes in sizes) {
            try {
                while (size < held.size) {
                    held[size] = ByteArray(bytes)
                    size++
                }
            } catch (_: OutOfMemoryError) {
            }
        }
    }

    @JvmStatic
    fun main(args: Array<String>) {
        val store = FileReportStore(Path(args.single()))
        val app = someApp()
        val thrown = OutOfMemoryError("full")
        var escaped: Throwable? = null
        var unnamed = 0
        // Of the last round alone, as the first ones may leave no room for an Instant.
        var isTimed = false
        for (round in 0 until ROUNDS) {
            fill()
            for (freed in 0 until round * FREED_PER_ROUND) if (size > 0) held[--size] = null
            try {
                val report = app.recordCrash(store, thrown).report
                if (report.app != "echo") unnamed++
                isTimed = report.crashedAt != null
            } catch (e: Throwable) {
                escaped = e
            }
        }
        held.fill(null)
        val isFine = escaped == null && unnamed == 0 && isTimed
        println(if (isFine) "fine" else "escaped: $escaped, without the app: $unnamed, last with a time: $isTimed")
        exitProcess(0)
    }
}
