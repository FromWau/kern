package com.fromwau.kern.fs

import com.fromwau.kern.ffm.OpenFlag
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertSuccess
import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_INT
import java.lang.invoke.MethodHandle
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

/** Reads of a file another open holds a write lease on, which the kernel holds back until the holder lets go. */
class LeaseJvmTest {
    private val dir = newTempDir()

    @AfterTest
    fun cleanUp() {
        dir.deleteTree()
    }

    @Test
    fun `a read of a leased file waits until the holder lets go`() {
        val file = (dir / "shared.txt").also { it.writeText("leased").assertSuccess() }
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
            val started = TimeSource.Monotonic.markNow()

            val read = file.readText()
            val took = started.elapsedNow()
            letGo.join()

            assertEquals(Ok("leased"), read)
            assertTrue(took >= 200.milliseconds, "read after $took")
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

        private val linker = Linker.nativeLinker()

        private fun handle(
            name: String,
            descriptor: FunctionDescriptor,
            vararg options: Linker.Option,
        ): MethodHandle = linker.downcallHandle(linker.defaultLookup().find(name).orElseThrow(), descriptor, *options)

        val open = handle(
            "open",
            FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT),
            Linker.Option.firstVariadicArg(2),
        )
        val fcntl = handle(
            "fcntl",
            FunctionDescriptor.of(JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT),
            Linker.Option.firstVariadicArg(2),
        )
        val close = handle("close", FunctionDescriptor.of(JAVA_INT, JAVA_INT))
        val signal = handle("signal", FunctionDescriptor.of(ADDRESS, JAVA_INT, ADDRESS))
    }
}
