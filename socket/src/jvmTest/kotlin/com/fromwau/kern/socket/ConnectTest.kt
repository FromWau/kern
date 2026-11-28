package com.fromwau.kern.socket

import com.fromwau.kern.fs.deleteRecursively
import com.fromwau.kern.fs.test.scratchDir
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.result.errorOrNull
import kotlinx.coroutines.runBlocking
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.channels.ServerSocketChannel
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

/** [UnixSocket.connect] against a listening socket of the JDK's own, which a test closes or locks to fail it. */
class ConnectTest {
    private val scratch = scratchDir()
    private val dir: Path = Path.of(scratch.toString())
    private val path: Path = dir.resolve("peer")
    private val server: ServerSocketChannel = ServerSocketChannel.open(StandardProtocolFamily.UNIX).apply {
        bind(UnixDomainSocketAddress.of(path))
    }

    @AfterTest
    fun tearDown() {
        server.close()
        scratch.deleteRecursively().assertSuccess()
    }

    @Test
    fun `no socket file says which path it looked at`() = runBlocking<Unit> {
        val missing = dir.resolve("absent").toString()

        assertEquals(Err(SocketError.NotFound(missing)), UnixSocket.connect(missing))
    }

    @Test
    fun `a path holding a NUL names no socket rather than throwing`() = runBlocking<Unit> {
        val invalid = "$path\u0000"

        assertEquals(Err(SocketError.NotFound(invalid)), UnixSocket.connect(invalid))
    }

    @Test
    fun `a socket file nobody listens on any more is refused and not a missing socket`() = runBlocking<Unit> {
        server.close()

        assertEquals(Err(SocketError.Refused(path.toString())), UnixSocket.connect(path.toString()))
    }

    @Test
    fun `a socket this user may not connect to is a failure apart from a refused one`() = runBlocking<Unit> {
        Files.setPosixFilePermissions(path, emptySet())

        assertIs<SocketError.Failed>(UnixSocket.connect(path.toString()).errorOrNull())
    }

    @Test
    fun `ktor is not on the JVM's classpath`() {
        assertFailsWith<ClassNotFoundException> { Class.forName("io.ktor.network.sockets.Socket") }
    }
}
