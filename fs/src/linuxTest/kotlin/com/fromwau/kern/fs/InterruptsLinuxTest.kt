@file:OptIn(ExperimentalForeignApi::class, ObsoleteWorkersApi::class)

package com.fromwau.kern.fs

import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertError
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.test.support.interrupts.kern_test_start_interrupting
import com.fromwau.kern.test.support.interrupts.kern_test_stop_interrupting
import kotlin.native.concurrent.ObsoleteWorkersApi
import kotlin.native.concurrent.TransferMode
import kotlin.native.concurrent.Worker
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import platform.posix.O_NONBLOCK
import platform.posix.O_WRONLY
import platform.posix.close
import platform.posix.open
import platform.posix.usleep
import platform.posix.write

/** Calls that wait, made while a handler installed without SA_RESTART keeps cutting them short with EINTR. */
class InterruptsLinuxTest {
    private val dir = newTempDir()
    private val worker = Worker.start()

    @AfterTest
    fun cleanUp() {
        worker.requestTermination().result
        dir.deleteTree()
    }

    @Test
    fun `a FIFO open with streams keeps waiting for its writer through signals`() {
        val fifo = (dir / "pipe").makeFifo()
        val writing = worker.execute(TransferMode.SAFE, { fifo.toString() }) { path ->
            usleep(WRITER_DELAY_MICROS)
            // Not waiting for a reader, so a reader that gave up leaves no writer behind.
            val deadline = TimeSource.Monotonic.markNow() + 5.seconds
            var descriptor = open(path, O_WRONLY or O_NONBLOCK)
            while (descriptor < 0 && deadline.hasNotPassedNow()) {
                usleep(1_000u)
                descriptor = open(path, O_WRONLY or O_NONBLOCK)
            }
            if (descriptor < 0) return@execute
            val bytes = "ready".encodeToByteArray()
            val _ = bytes.usePinned { write(descriptor, it.addressOf(0), bytes.size.convert()) }
            close(descriptor)
        }

        (val read = answer, val signals) = interrupted { fifo.readText(streams = true) }
        writing.result

        assertTrue(signals > 0)
        assertEquals(Ok("ready"), read)
    }

    @Test
    fun `a lock wait lasts its whole wait through signals`() {
        val lockFile = dir / ".app.lock"
        val wait = 300.milliseconds
        lockFile.tryLock().assertSuccess().use {
            val started = TimeSource.Monotonic.markNow()
            (val answer, val signals) = interrupted { lockFile.withLock(wait) { } }
            val took = started.elapsedNow()

            assertTrue(signals > 0)
            assertEquals(wait, answer.assertError<FileError.LockBusy>().waited)
            assertTrue(took >= wait, "gave up after $took")
        }
    }

    @Test
    fun `a pause lasts its whole time through signals`() {
        val started = TimeSource.Monotonic.markNow()
        (val slept = answer, val signals) = interrupted { sleepMillis(PAUSE.inWholeMilliseconds) }
        val took = started.elapsedNow()

        assertTrue(signals > 0)
        assertTrue(slept)
        assertTrue(took >= PAUSE, "woke after $took")
    }

    /** What [block] answers while this thread gets a signal every millisecond, with how many were sent. */
    private fun <T> interrupted(block: () -> T): Interrupted<T> {
        check(kern_test_start_interrupting(INTERVAL_NANOS) == 0)
        var sent = 0L
        val answer = try {
            block()
        } finally {
            sent = kern_test_stop_interrupting()
        }
        return Interrupted(answer, sent)
    }

    private companion object {
        const val INTERVAL_NANOS = 1_000_000L
        const val WRITER_DELAY_MICROS = 200_000u
        val PAUSE: Duration = 200.milliseconds
    }
}

private data class Interrupted<T>(val answer: T, val signals: Long)
