package com.fromwau.kern.terminal

import com.fromwau.kern.host.SystemCause
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.convert
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.usePinned
import platform.posix.EBADF
import platform.posix.ENOSPC
import platform.posix.O_WRONLY
import platform.posix.SIGPIPE
import platform.posix.SIG_IGN
import platform.posix.close
import platform.posix.fclose
import platform.posix.fdopen
import platform.posix.fopen
import platform.posix.fread
import platform.posix.open
import platform.posix.pipe
import platform.posix.rewind
import platform.posix.signal
import platform.posix.tmpfile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

@OptIn(ExperimentalForeignApi::class)
class StdioSinkTest {

    @Test
    fun `a write the device refuses is Refused with its cause and errno`() {
        val full = assertNotNull(fopen("/dev/full", "w"))
        try {
            val sink = StdioSink(full, Stream.Out)
            sink.write("text".encodeToByteArray())
            assertEquals(WriteError.Refused(Stream.Out, SystemCause.NoSpace, ENOSPC), sink.failure)
        } finally {
            fclose(full)
        }
    }

    @Test
    fun `a write to a closed descriptor is Refused as BadDescriptor`() {
        val descriptor = open("/dev/null", O_WRONLY)
        check(descriptor >= 0)
        val file = assertNotNull(fdopen(descriptor, "w"))
        close(descriptor)
        try {
            val sink = StdioSink(file, Stream.Err)
            sink.write("text".encodeToByteArray())
            assertEquals(WriteError.Refused(Stream.Err, SystemCause.BadDescriptor, EBADF), sink.failure)
        } finally {
            fclose(file)
        }
    }

    @Test
    fun `a write to a pipe whose reader is gone is BrokenPipe`() {
        // Ignored for the test: by default the signal ends the process before the write can fail.
        val previous = signal(SIGPIPE, SIG_IGN)
        try {
            val writer = memScoped {
                val ends = allocArray<IntVar>(2)
                check(pipe(ends) == 0)
                close(ends[0])
                assertNotNull(fdopen(ends[1], "w"))
            }
            try {
                val sink = StdioSink(writer, Stream.Out)
                sink.write("text".encodeToByteArray())
                assertEquals(WriteError.BrokenPipe(Stream.Out), sink.failure)
            } finally {
                fclose(writer)
            }
        } finally {
            signal(SIGPIPE, previous)
        }
    }

    @Test
    fun `a write keeps every byte after a NUL`() {
        val file = assertNotNull(tmpfile())
        try {
            StdioSink(file, Stream.Out).write("a\u0000b\n".encodeToByteArray())
            rewind(file)
            val read = ByteArray(16)
            val count = read.usePinned { fread(it.addressOf(0), 1u, read.size.convert(), file).toInt() }
            assertEquals("a\u0000b\n", read.decodeToString(0, count))
        } finally {
            fclose(file)
        }
    }

    @Test
    fun `a write that lands is no failure`() {
        val file = assertNotNull(tmpfile())
        try {
            val sink = StdioSink(file, Stream.Out)
            sink.write("text".encodeToByteArray())
            assertNull(sink.failure)
        } finally {
            fclose(file)
        }
    }
}
