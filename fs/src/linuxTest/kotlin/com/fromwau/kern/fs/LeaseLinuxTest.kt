@file:OptIn(ExperimentalForeignApi::class, ObsoleteWorkersApi::class)

package com.fromwau.kern.fs

import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertSuccess
import kotlin.native.concurrent.ObsoleteWorkersApi
import kotlin.native.concurrent.TransferMode
import kotlin.native.concurrent.Worker
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimedValue
import kotlin.time.measureTimedValue
import kotlinx.cinterop.ExperimentalForeignApi
import platform.posix.F_UNLCK
import platform.posix.F_WRLCK
import platform.posix.O_CLOEXEC
import platform.posix.O_RDWR
import platform.posix.SIGIO
import platform.posix.SIG_IGN
import platform.posix.close
import platform.posix.fcntl
import platform.posix.open
import platform.posix.signal
import platform.posix.usleep

/** Reads and locks of a file another open holds a write lease on, which the kernel holds back until the holder lets go. */
class LeaseLinuxTest {
    private val dir = newTempDir()
    private val worker = Worker.start()

    @AfterTest
    fun cleanUp() {
        worker.requestTermination().result
        dir.deleteTree()
    }

    @Test
    fun `a read of a leased file waits until the holder lets go`() {
        val file = (dir / "shared.txt").also { it.writeText("leased").assertSuccess() }

        (val read = value, val took = duration) = whileLeased(file) { file.readText() }

        assertEquals(Ok("leased"), read)
        assertTrue(took >= 200.milliseconds, "read after $took")
    }

    @Test
    fun `a lock of a leased file waits until the holder lets go`() {
        val file = (dir / "run.lock").also { it.writeText("").assertSuccess() }

        (val lock = value, val took = duration) = whileLeased(file) { file.tryLock() }

        lock.assertSuccess().close()
        assertTrue(took >= 200.milliseconds, "locked after $took")
    }

    /** Runs [block] while another open has a write lease on [file], let go only some time after [block] began. */
    private fun <T> whileLeased(
        file: Path,
        block: () -> T,
    ): TimedValue<T> {
        // The kernel tells the holder by SIGIO, which would otherwise end this process.
        val previous = signal(SIGIO, SIG_IGN)
        try {
            val holder = open(file.toString(), O_RDWR or O_CLOEXEC)
            check(holder >= 0)
            check(fcntl(holder, F_SETLEASE, F_WRLCK) == 0)
            val letGo = worker.execute(TransferMode.SAFE, { holder }) { descriptor ->
                usleep(HOLD_MICROS)
                fcntl(descriptor, F_SETLEASE, F_UNLCK)
                close(descriptor)
            }
            return measureTimedValue(block).also { val _ = letGo.result }
        } finally {
            signal(SIGIO, previous)
        }
    }

    private companion object {
        // Linux's F_SETLEASE, which the Kotlin/Native headers leave out.
        const val F_SETLEASE = 1024
        const val HOLD_MICROS = 300_000u
    }
}
