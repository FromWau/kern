@file:OptIn(ExperimentalForeignApi::class, ObsoleteWorkersApi::class)

package com.fromwau.kern.terminal

import kotlin.native.concurrent.ObsoleteWorkersApi
import kotlin.native.concurrent.TransferMode
import kotlin.native.concurrent.Worker
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.set
import kotlinx.cinterop.staticCFunction
import platform.posix.EAGAIN
import platform.posix.F_GETFL
import platform.posix.F_SETFL
import platform.posix.O_NONBLOCK
import platform.posix.SIGALRM
import platform.posix.close
import platform.posix.fclose
import platform.posix.fcntl
import platform.posix.fdopen
import platform.posix.pipe
import platform.posix.posix_errno
import platform.posix.pthread_kill
import platform.posix.pthread_self
import platform.posix.read
import platform.posix.sigaction
import platform.posix.sigemptyset
import platform.posix.usleep
import platform.posix.write

class StdioSinkInterruptTest {
    @Test
    fun `a write a signal interrupts while the pipe is full goes on and writes every byte`() {
        val (reader, writer) = memScoped {
            val ends = allocArray<IntVar>(2)
            check(pipe(ends) == 0)
            ends[0] to ends[1]
        }
        val filled = fill(writer)
        val file = assertNotNull(fdopen(writer, "w"))
        val text = "x".repeat(100_000)
        val worker = Worker.start()
        // Interrupts the blocked write once, then drains the pipe to its end, counting every byte.
        val drained = worker.execute(TransferMode.SAFE, { pthread_self() to reader }) { (writing, fd) ->
            usleep(300_000u)
            pthread_kill(writing, SIGALRM)
            usleep(300_000u)
            var total = 0L
            memScoped {
                val buffer = allocArray<ByteVar>(65_536)
                while (true) {
                    val count = read(fd, buffer, 65_536u)
                    if (count <= 0) break
                    total += count
                }
            }
            close(fd)
            total
        }
        try {
            withAlarmInterrupting {
                val sink = StdioSink(file, Stream.Out)
                sink.write(text.encodeToByteArray())
                assertNull(sink.failure)
            }
        } finally {
            fclose(file)
            val total = drained.result
            worker.requestTermination().result
            assertEquals(filled + text.length, total)
        }
    }

    /** Writes into the pipe until it is full, returning how many bytes that took. */
    private fun fill(writer: Int): Long {
        val flags = fcntl(writer, F_GETFL)
        check(fcntl(writer, F_SETFL, flags or O_NONBLOCK) == 0)
        var total = 0L
        memScoped {
            val buffer = allocArray<ByteVar>(4096)
            for (i in 0 until 4096) buffer[i] = 'f'.code.toByte()
            while (true) {
                val count = write(writer, buffer, 4096u)
                if (count < 0) {
                    check(posix_errno() == EAGAIN)
                    break
                }
                total += count
            }
        }
        check(fcntl(writer, F_SETFL, flags) == 0)
        return total
    }

    /** Runs [block] with a SIGALRM handler installed without `SA_RESTART`, so the signal fails a blocked write. */
    private fun withAlarmInterrupting(block: () -> Unit) = memScoped {
        val action = alloc<sigaction>()
        action.__sigaction_handler.sa_handler = staticCFunction { _: Int -> }
        action.sa_flags = 0
        sigemptyset(action.sa_mask.ptr)
        val previous = alloc<sigaction>()
        check(sigaction(SIGALRM, action.ptr, previous.ptr) == 0)
        try {
            block()
        } finally {
            sigaction(SIGALRM, previous.ptr, null)
        }
    }
}
