@file:OptIn(ExperimentalForeignApi::class, ObsoleteWorkersApi::class)

package com.fromwau.kern.fs

import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertError
import com.fromwau.kern.result.map
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.usePinned
import kotlinx.io.Buffer
import kotlinx.io.readString
import platform.windows.CloseHandle
import platform.windows.ConnectNamedPipe
import platform.windows.CreateFileW
import platform.windows.CreateNamedPipeW
import platform.windows.DWORDVar
import platform.windows.FlushFileBuffers
import platform.windows.GENERIC_READ
import platform.windows.HANDLE
import platform.windows.INVALID_HANDLE_VALUE
import platform.windows.OPEN_EXISTING
import platform.windows.PIPE_ACCESS_OUTBOUND
import platform.windows.PIPE_TYPE_BYTE
import platform.windows.PIPE_WAIT
import platform.windows.WriteFile
import kotlin.native.concurrent.ObsoleteWorkersApi
import kotlin.native.concurrent.TransferMode
import kotlin.native.concurrent.Worker
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.uuid.Uuid

class PipesMingwTest {
    @Test
    fun `a named pipe with one instance opens for reading and ends when its writer closes`() = memScoped {
        val name = "\\\\.\\pipe\\kern-${Uuid.random()}"
        val server = onePipeInstance(name)
        var serverOpen = true
        try {
            openFileSource(Path(name), streams = true).use { source ->
                val _ = ConnectNamedPipe(server, null)
                val written = alloc<DWORDVar>()
                val _ = "hello".encodeToByteArray().usePinned { WriteFile(server, it.addressOf(0), 5u, written.ptr, null) }
                val read = Buffer()

                assertEquals(5L, source.readAtMostTo(read, 64L))
                assertEquals("hello", read.readString())
                CloseHandle(server)
                serverOpen = false
                assertEquals(-1L, source.readAtMostTo(read, 64L))
            }
        } finally {
            if (serverOpen) CloseHandle(server)
        }
    }

    @Test
    fun `a named pipe is a Fifo and looking it up connects to its server`() {
        val name = "\\\\.\\pipe\\kern-${Uuid.random()}"
        val server = onePipeInstance(name)
        try {
            assertEquals(Ok(FileType.Fifo), Path(name).fileType())

            // The look-up took the one instance there is, so the next finds the pipe busy.
            val _ = Path(name).fileType().assertError<FileError.Inaccessible>()
        } finally {
            CloseHandle(server)
        }
    }

    @Test
    fun `a named pipe with one instance is read whole with streams`() {
        val name = "\\\\.\\pipe\\kern-${Uuid.random()}"
        val server = onePipeInstance(name)
        val worker = Worker.start()
        try {
            val serving = worker.execute(TransferMode.SAFE, { PipeServer(server) }) { it.serve() }
            val read = Path(name).readBytes(streams = true).map { it.decodeToString() }
            if (read !is Ok) releaseServer(name)
            val _ = serving.result

            assertEquals(Ok("hello"), read)
        } finally {
            worker.requestTermination().result
        }
    }

    @Test
    fun `a named pipe with spare instances is read trusted with streams`() {
        val name = "\\\\.\\pipe\\kern-${Uuid.random()}"
        val servers = List(SPARE_INSTANCES) { pipeInstance(name, SPARE_INSTANCES) }
        val workers = List(SPARE_INSTANCES) { Worker.start() }
        try {
            val serving = workers.zip(servers) { worker, server ->
                worker.execute(TransferMode.SAFE, { PipeServer(server) }) { it.serve() }
            }
            val read = Path(name).readText(trusted = true, streams = true)
            // The look-ups before the read each took an instance; the rest still wait for a client.
            repeat(SPARE_INSTANCES) { releaseServer(name) }
            serving.forEach { val _ = it.result }

            assertEquals(Ok("hello"), read)
        } finally {
            workers.forEach { it.requestTermination().result }
        }
    }
}

/** One instance of the pipe [name], so an open that only looks at it takes it and the next open finds it busy. */
private fun onePipeInstance(name: String): HANDLE = pipeInstance(name, 1)

/** An instance of the pipe [name], which may have up to [instances] of them. */
private fun pipeInstance(
    name: String,
    instances: Int,
): HANDLE {
    val server = CreateNamedPipeW(
        name,
        PIPE_ACCESS_OUTBOUND.convert(),
        (PIPE_TYPE_BYTE or PIPE_WAIT).convert(),
        instances.convert(),
        4096u,
        4096u,
        0u,
        null,
    )
    assertNotEquals(INVALID_HANDLE_VALUE, server)
    return server!!
}

// Enough instances for the trusted read's look-ups and the read itself, each of which connects as a client.
private const val SPARE_INSTANCES = 8

/** Waits for a client of [server], writes "hello" to it, waits until it has read that, and closes the pipe. */
private class PipeServer(private val server: HANDLE) {
    fun serve() = memScoped {
        // Zero with ERROR_PIPE_CONNECTED when the client came first, which is a good connection too.
        val _ = ConnectNamedPipe(server, null)
        val written = alloc<DWORDVar>()
        val sent = "hello".encodeToByteArray().usePinned { WriteFile(server, it.addressOf(0), 5u, written.ptr, null) }
        if (sent != 0) {
            val _ = FlushFileBuffers(server)
        }
        CloseHandle(server)
    }
}

/** Connects to the pipe [name] once and leaves, so a server still waiting for a client after a failed read returns. */
private fun releaseServer(name: String) {
    val client = CreateFileW(name, GENERIC_READ, 0u, null, OPEN_EXISTING.convert(), 0u, null)
    if (client != INVALID_HANDLE_VALUE) CloseHandle(client)
}
