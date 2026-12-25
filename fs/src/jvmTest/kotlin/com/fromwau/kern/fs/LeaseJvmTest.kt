package com.fromwau.kern.fs

import com.fromwau.kern.ffm.OpenFlag
import com.fromwau.kern.ffm.libcHandle
import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.hostOs
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertSuccess
import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_INT
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimedValue
import kotlin.time.measureTimedValue
import org.junit.jupiter.api.Assumptions.assumeTrue

/** Reads and writes of a file under another open's write lease, which the kernel holds back until the holder lets go. */
class LeaseJvmTest {
    private val dir = newTempDir()

    @AfterTest
    fun cleanUp() {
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
    fun `a write and an append and a lock of a leased file wait until the holder lets go`() {
        val opens = mapOf<String, (Path) -> AutoCloseable>(
            "write" to { openFileSink(it, append = false) },
            "append" to { it.openAppend().assertSuccess() },
            "lock" to { it.tryLock().assertSuccess() },
        )
        for ((val name = key, val open = value) in opens) {
            val file = (dir / "shared-$name").also { it.writeText("leased").assertSuccess() }

            (val opened = value, val took = duration) = whileLeased(file) { open(file) }
            opened.close()

            assertTrue(took >= 200.milliseconds, "$name after $took")
        }
    }

    /** Runs [block] while another open has a write lease on [file], let go only some time after [block] began. */
    private fun <T> whileLeased(
        file: Path,
        block: () -> T,
    ): TimedValue<T> {
        assumeTrue(hostOs == HostOs.Linux, "only Linux has leases")
        // The kernel tells the holder by SIGIO, which would otherwise end this process.
        val previous = signal.invokeWithArguments(SIGIO, SIG_IGN) as MemorySegment
        try {
            val holder = Arena.ofConfined().use { arena ->
                val flags = O_RDWR or OpenFlag.CLOEXEC.bit
                open.invokeWithArguments(arena.allocateFrom(file.toString()), flags) as Int
            }
            check(holder >= 0)
            check(fcntl.invokeWithArguments(holder, F_SETLEASE, F_WRLCK) as Int == 0)
            val letGo = thread(isDaemon = true) {
                Thread.sleep(HOLD_MILLIS)
                val _ = fcntl.invokeWithArguments(holder, F_SETLEASE, F_UNLCK) as Int
                val _ = close.invokeWithArguments(holder) as Int
            }
            return try {
                measureTimedValue(block)
            } finally {
                letGo.join()
            }
        } finally {
            val _ = signal.invokeWithArguments(SIGIO, previous)
        }
    }

    private companion object {
        const val O_RDWR = 2
        const val SIGIO = 29
        const val F_SETLEASE = 1024
        const val F_WRLCK = 1
        const val F_UNLCK = 2
        const val HOLD_MILLIS = 300L
        val SIG_IGN: MemorySegment = MemorySegment.ofAddress(1)

        val open = libcHandle(
            "open",
            FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT),
            Linker.Option.firstVariadicArg(2),
        )
        val fcntl = libcHandle(
            "fcntl",
            FunctionDescriptor.of(JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT),
            Linker.Option.firstVariadicArg(2),
        )
        val close = libcHandle("close", FunctionDescriptor.of(JAVA_INT, JAVA_INT))
        val signal = libcHandle("signal", FunctionDescriptor.of(ADDRESS, JAVA_INT, ADDRESS))
    }
}
