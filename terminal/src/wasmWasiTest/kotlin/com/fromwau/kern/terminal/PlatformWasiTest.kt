@file:OptIn(ExperimentalWasmInterop::class)

package com.fromwau.kern.terminal

import com.fromwau.kern.env.SystemVariables
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.wasm.ExperimentalWasmInterop
import kotlin.wasm.unsafe.Pointer
import kotlin.wasm.unsafe.UnsafeWasmMemoryApi

/** Runs under a WASI host, where the test task's output is captured rather than a terminal. */
class PlatformWasiTest {

    @Test
    fun `writes to both streams land`() {
        val terminal = defaultTerminal()
        terminal.out("kern terminal test: standard output\n")
        terminal.err("kern terminal test: standard error\n")
        assertEquals(Ok(Unit), terminal.writeResult())
    }

    @Test
    fun `captured output is not a terminal`() {
        val io = platformIo()
        assertEquals(false, io.isTty())
        assertEquals(false, io.errIsTty())
    }

    @Test
    fun `a write the host refuses is Refused with its cause and WASI errno`() {
        // WASI's EBADF: the host has no descriptor 99.
        val stream = WasiStream(99, Stream.Out)

        stream.write("lost\n".encodeToByteArray())

        assertEquals(WriteError.Refused(Stream.Out, SystemCause.BadDescriptor, 8), stream.failure)
    }

    @Test
    fun `a write the host answers with EPIPE is BrokenPipe`() {
        // WASI's EPIPE.
        val stream = WasiStream(1, Stream.Err) { _, _, _, _ -> 64 }

        stream.write("lost\n".encodeToByteArray())

        assertEquals(WriteError.BrokenPipe(Stream.Err), stream.failure)
    }

    @OptIn(UnsafeWasmMemoryApi::class)
    @Test
    fun `a write the host takes none of is Refused as WriteZero with no errno`() {
        val stream = WasiStream(1, Stream.Out) { _, _, _, written ->
            Pointer(written.toUInt()).storeInt(0)
            0
        }

        stream.write("lost\n".encodeToByteArray())

        assertEquals(WriteError.Refused(Stream.Out, SystemCause.WriteZero, null), stream.failure)
    }

    @OptIn(UnsafeWasmMemoryApi::class)
    @Test
    fun `a write the host interrupts goes on with every byte`() {
        val taken = mutableListOf<Int>()
        // WASI's EINTR first, then three bytes a call.
        val stream = WasiStream(1, Stream.Out) { _, iovs, _, written ->
            if (taken.isEmpty() && taken.add(0)) return@WasiStream 27
            val taking = minOf(Pointer((iovs + 4).toUInt()).loadInt(), 3)
            taken += taking
            Pointer(written.toUInt()).storeInt(taking)
            0
        }

        stream.write("interrupted\n".encodeToByteArray())

        assertNull(stream.failure)
        assertEquals(12, taken.sum())
    }

    @OptIn(UnsafeWasmMemoryApi::class)
    @Test
    fun `a write the host answers with EAGAIN waits and goes on with every byte`() {
        var calls = 0
        var taken = 0
        // WASI's EAGAIN twice, as from a full non-blocking pipe, then all of it.
        val stream = WasiStream(1, Stream.Out) { _, iovs, _, written ->
            if (++calls <= 2) return@WasiStream 6
            taken = Pointer((iovs + 4).toUInt()).loadInt()
            Pointer(written.toUInt()).storeInt(taken)
            0
        }

        stream.write("would block\n".encodeToByteArray())

        assertNull(stream.failure)
        assertEquals(12, taken)
    }

    @Test
    fun `a read of a descriptor the host does not have is Unavailable`() {
        // WASI's EBADF: the host has no descriptor 99.
        assertEquals(Err(ReadError.Unavailable), readChunk(99, ByteArray(16)))
    }

    // WASI matches a name exactly whatever the host, and Windows stores PATH as Path.
    @Test
    fun `the environment is read from the host`() {
        val names = SystemVariables.allOs().keys.mapNotNull { it.toStringOrNull() }
        val name = names.first { it.equals("PATH", ignoreCase = true) }

        assertNotNull(platformIo().env(name))
    }
}
