package com.fromwau.kern.terminal

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import platform.posix.O_BINARY
import platform.posix._pipe
import platform.posix.close
import platform.posix.fclose
import platform.posix.fdopen
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

@OptIn(ExperimentalForeignApi::class)
class StdioSinkMingwTest {
    @Test
    fun `a write to a pipe whose reader is gone is BrokenPipe`() {
        val writer = memScoped {
            val ends = allocArray<IntVar>(2)
            check(_pipe(ends, 4096u, O_BINARY) == 0)
            close(ends[0])
            assertNotNull(fdopen(ends[1], "wb"))
        }
        try {
            val sink = StdioSink(writer, Stream.Out)
            sink.write("text".encodeToByteArray())
            assertEquals(WriteError.BrokenPipe(Stream.Out), sink.failure)
        } finally {
            fclose(writer)
        }
    }
}
