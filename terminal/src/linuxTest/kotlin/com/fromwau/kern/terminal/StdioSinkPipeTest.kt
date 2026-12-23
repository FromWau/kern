@file:OptIn(ExperimentalForeignApi::class, ObsoleteWorkersApi::class)

package com.fromwau.kern.terminal

import com.fromwau.kern.host.SystemCause
import kotlin.native.concurrent.ObsoleteWorkersApi
import kotlin.native.concurrent.TransferMode
import kotlin.native.concurrent.Worker
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import platform.posix.EAGAIN
import platform.posix.FILE
import platform.posix.F_GETFL
import platform.posix.F_SETFL
import platform.posix.O_NONBLOCK
import platform.posix.close
import platform.posix.fclose
import platform.posix.fcntl
import platform.posix.fdopen
import platform.posix.fputs
import platform.posix.read

class StdioSinkPipeTest {
    @Test
    fun `what the program printed through C before a write comes before it`() {
        (val reader, val writer) = openPipe()
        val file = assertNotNull(fdopen(writer, "w"))

        fputs("one ", file)
        StdioSink(file, Stream.Out).write("two ".encodeToByteArray())
        fputs("three", file)
        fclose(file)

        assertEquals("one two three", readToEnd(reader).decodeToString())
    }

    @Test
    fun `writes of several threads longer than a pipe takes at once never mix`() {
        (val reader, val writer) = openPipe()
        val file = assertNotNull(fdopen(writer, "w"))
        val writers = "abcd".map { letter ->
            val line = "$letter".repeat(LINE_LENGTH) + "\n"
            Worker.start() to { writeLines(file, line) }
        }
        val ends = writers.map { (val worker = first, val job = second) ->
            worker.execute(TransferMode.SAFE, { job }) { it() }
        }
        val closing = Worker.start()
        val closed = closing.execute(TransferMode.SAFE, { { ends.forEach { it.result }; fclose(file) } }) { it() }

        val lines = readToEnd(reader).decodeToString().lines().dropLast(1)
        val _ = closed.result
        (writers.map { it.first } + closing).forEach { it.requestTermination().result }

        assertEquals(LINES * writers.size, lines.size)
        assertEquals(emptyList(), lines.filter { it.length != LINE_LENGTH || it.toSet().size != 1 }.map { it.take(20) })
    }

    @Test
    fun `a full pipe that does not block takes what fits and is Refused with EAGAIN`() {
        (val reader, val writer) = openPipe()
        check(fcntl(writer, F_SETFL, fcntl(writer, F_GETFL) or O_NONBLOCK) == 0)
        val file = assertNotNull(fdopen(writer, "w"))
        val sink = StdioSink(file, Stream.Out)

        sink.write(ByteArray(1_000_000) { 'x'.code.toByte() })

        assertEquals(WriteError.Refused(Stream.Out, SystemCause.ofErrno(EAGAIN), EAGAIN), sink.failure)
        close(writer)
        assertEquals(PIPE_CAPACITY, readToEnd(reader).size)
    }

    private companion object {
        const val LINES = 100
        const val LINE_LENGTH = 100_000

        /** What a Linux pipe holds, unless it was asked for more. */
        const val PIPE_CAPACITY = 65_536

        // A sink of its own for each thread, as each Terminal has.
        fun writeLines(file: CPointer<FILE>, line: String) {
            val sink = StdioSink(file, Stream.Out)
            repeat(LINES) { sink.write(line.encodeToByteArray()) }
            assertNull(sink.failure)
        }

        fun readToEnd(fd: Int): ByteArray {
            val chunks = ArrayList<ByteArray>()
            val buffer = ByteArray(PIPE_CAPACITY)
            while (true) {
                val count = buffer.usePinned { read(fd, it.addressOf(0), buffer.size.convert()) }.toInt()
                if (count <= 0) break
                chunks += buffer.copyOf(count)
            }
            val _ = close(fd)
            val all = ByteArray(chunks.sumOf { it.size })
            var at = 0
            for (chunk in chunks) {
                chunk.copyInto(all, at)
                at += chunk.size
            }
            return all
        }
    }
}
