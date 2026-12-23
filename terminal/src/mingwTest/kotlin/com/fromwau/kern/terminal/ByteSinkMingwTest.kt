package com.fromwau.kern.terminal

import kotlinx.cinterop.CPointed
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.convert
import kotlinx.cinterop.cValue
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.toCPointer
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import platform.posix.FILE
import platform.posix.O_BINARY
import platform.posix.O_TEXT
import platform.posix._get_osfhandle
import platform.posix._pipe
import platform.posix.close
import platform.posix.fclose
import platform.posix.fdopen
import platform.posix.fileno
import platform.posix.read
import platform.windows.AllocConsole
import platform.windows.CONSOLE_TEXTMODE_BUFFER
import platform.windows.COORD
import platform.windows.CloseHandle
import platform.windows.CreateConsoleScreenBuffer
import platform.windows.DWORDVar
import platform.windows.FreeConsole
import platform.windows.GENERIC_READ
import platform.windows.GENERIC_WRITE
import platform.windows.HANDLE
import platform.windows.INVALID_HANDLE_VALUE
import platform.windows.ReadConsoleOutputCharacterW
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalForeignApi::class)
class ByteSinkMingwTest {
    /** A pipe's read end as a descriptor and its write end as a C stream. */
    private data class StreamPipe(val reader: Int, val writer: CPointer<FILE>)

    /** A pipe opened in [mode], its write end as a C stream. */
    private fun pipe(mode: Int): StreamPipe = memScoped {
        val ends = allocArray<IntVar>(2)
        check(_pipe(ends, 4096u, mode) == 0)
        StreamPipe(ends[0], checkNotNull(fdopen(ends[1], if (mode == O_BINARY) "wb" else "w")))
    }

    @Test
    fun `a pipe is written the bytes as they are through its C stream`() {
        (val reader, val writer) = pipe(O_BINARY)
        try {
            val handle = _get_osfhandle(fileno(writer)).toCPointer<CPointed>()
            val sink = byteSink(handle, writer, Stream.Out)
            assertIs<StdioSink>(sink)
            sink.write(byteArrayOf(0xC3.toByte(), 0xA9.toByte(), 0xE9.toByte(), 0))
            assertEquals(listOf(0xC3, 0xA9, 0xE9, 0), readBytes(reader, 4))
        } finally {
            fclose(writer)
            close(reader)
        }
    }

    @Test
    fun `a stream in binary mode writes a newline as LF alone`() {
        (val reader, val writer) = pipe(O_TEXT)
        try {
            StdioSink(binary(writer), Stream.Out).write("a\nb\n".encodeToByteArray())
            fclose(writer)
            assertEquals("a\nb\n".map { it.code }, readBytes(reader, 4))
            assertEquals(0, readBytes(reader, 1).size)
        } finally {
            close(reader)
        }
    }

    @Test
    fun `a console is written as UTF-16 whatever its code page`() {
        // A test process may run without a console; one of its own is freed again.
        val allocated = AllocConsole() != 0
        val buffer = CreateConsoleScreenBuffer(
            GENERIC_READ or GENERIC_WRITE.toUInt(),
            0u,
            null,
            CONSOLE_TEXTMODE_BUFFER.convert(),
            null,
        )
        try {
            assertTrue(buffer != null && buffer != INVALID_HANDLE_VALUE)
            val sink = byteSink(buffer, null, Stream.Out)
            assertIs<ConsoleSink>(sink)
            val text = "café ü Ж"
            sink.write(text.encodeToByteArray())
            assertNull(sink.failure)
            assertEquals(text, consoleText(buffer, text.length))
        } finally {
            buffer?.let(::CloseHandle)
            if (allocated) FreeConsole()
        }
    }

    @Test
    fun `a console shows each part of the bytes that is no UTF-8 as the replacement character`() {
        val allocated = AllocConsole() != 0
        val buffer = CreateConsoleScreenBuffer(
            GENERIC_READ or GENERIC_WRITE.toUInt(),
            0u,
            null,
            CONSOLE_TEXTMODE_BUFFER.convert(),
            null,
        )
        try {
            assertTrue(buffer != null && buffer != INVALID_HANDLE_VALUE)
            val sink = byteSink(buffer, null, Stream.Out)
            sink.write(byteArrayOf('c'.code.toByte(), 0xE9.toByte(), 'b'.code.toByte()))
            assertNull(sink.failure)
            assertEquals("c�b", consoleText(buffer, 3))
        } finally {
            buffer?.let(::CloseHandle)
            if (allocated) FreeConsole()
        }
    }

    /** The first [count] characters of the top line of [buffer]. */
    private fun consoleText(buffer: HANDLE, count: Int): String = memScoped {
        val chars = CharArray(count)
        val read = alloc<DWORDVar>()
        val done = chars.usePinned { pinned ->
            ReadConsoleOutputCharacterW(
                buffer,
                pinned.addressOf(0).reinterpret(),
                count.convert(),
                cValue<COORD> {
                    X = 0
                    Y = 0
                },
                read.ptr,
            )
        }
        check(done != 0)
        chars.concatToString(0, read.value.toInt())
    }

    /** Up to [count] bytes from [fd], fewer at its end. */
    private fun readBytes(fd: Int, count: Int): List<Int> {
        val bytes = ByteArray(count)
        var taken = 0
        while (taken < count) {
            val n = bytes.usePinned { pinned -> read(fd, pinned.addressOf(taken), (count - taken).convert()) }
            if (n <= 0) break
            taken += n
        }
        return bytes.take(taken).map { it.toInt() and 0xFF }
    }
}
