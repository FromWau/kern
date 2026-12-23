@file:OptIn(ExperimentalForeignApi::class, ObsoleteWorkersApi::class)

package com.fromwau.kern.terminal

import kotlin.native.concurrent.FutureState
import kotlin.native.concurrent.ObsoleteWorkersApi
import kotlin.native.concurrent.TransferMode
import kotlin.native.concurrent.Worker
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import platform.posix.close
import platform.posix.fclose
import platform.posix.fdopen
import platform.posix.fopen
import platform.posix.read
import platform.posix.usleep

/** More than a pipe holds. */
private const val STUCK_BYTES = 1_000_000

class StdioSinkStuckTest {
    @Test
    fun `a write to a stream that has failed does not wait for another one stuck on the same stream`() {
        (val reader, val writer) = openPipe()
        val pipe = assertNotNull(fdopen(writer, "w"))
        val full = assertNotNull(fopen("/dev/full", "w"))
        val failed = StdioSink(full, Stream.Out)
        failed.write("text".encodeToByteArray())
        assertNotNull(failed.failure)
        val stuckWorker = Worker.start()
        val failedWorker = Worker.start()
        val stuck = stuckWorker.execute(TransferMode.SAFE, { StdioSink(pipe, Stream.Out) }) { sink ->
            sink.write(ByteArray(STUCK_BYTES))
        }
        // Its first byte is out, so the stuck write holds the stream's lock.
        var drained = drain(reader, 1)

        val again = failedWorker.execute(TransferMode.SAFE, { failed }) { it.write("text".encodeToByteArray()) }
        val deadline = TimeSource.Monotonic.markNow() + 5.seconds
        while (again.state == FutureState.SCHEDULED && deadline.hasNotPassedNow()) usleep(1_000u)
        val state = again.state

        drained += drain(reader, STUCK_BYTES - drained)
        stuck.result
        again.result
        for (worker in listOf(stuckWorker, failedWorker)) worker.requestTermination().result
        fclose(pipe)
        fclose(full)
        close(reader)
        assertEquals(FutureState.COMPUTED, state)
        assertEquals(STUCK_BYTES, drained)
    }

    /** Reads [count] bytes from [fd], waiting for them, and answers how many came. */
    private fun drain(fd: Int, count: Int): Int {
        val buffer = ByteArray(count)
        var total = 0
        while (total < count) {
            val got = buffer.usePinned { read(fd, it.addressOf(total), (count - total).convert()) }.toInt()
            if (got <= 0) break
            total += got
        }
        return total
    }
}
