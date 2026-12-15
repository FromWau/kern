package com.fromwau.kern.socket

import com.fromwau.kern.fs.deleteRecursively
import com.fromwau.kern.fs.test.scratchDir
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.toJavaPathOrNull
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.assertSuccess
import kotlinx.coroutines.runBlocking
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.channels.ServerSocketChannel
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** [UnixSocket.connect] against a listening socket of the JDK's own, which a test closes or locks to fail it. */
class ConnectTest {
    private val scratch = scratchDir()
    private val path: Path = scratch / "peer"
    private val nioPath = checkNotNull(path.toJavaPathOrNull())
    private val server: ServerSocketChannel = ServerSocketChannel.open(StandardProtocolFamily.UNIX).apply {
        bind(UnixDomainSocketAddress.of(nioPath))
    }

    @AfterTest
    fun tearDown() {
        server.close()
        scratch.deleteRecursively().assertSuccess()
    }

    @Test
    fun `no socket file says which path it looked at`() = runBlocking<Unit> {
        val missing = scratch / "absent"

        assertEquals(Err(SocketError.NotFound(missing)), UnixSocket.connect(missing))
    }

    @Test
    fun `a path holding a NUL is InvalidPath rather than a throw`() = runBlocking<Unit> {
        val invalid = Path("$path\u0000")

        assertEquals(Err(SocketError.InvalidPath(invalid, PathProblem.Nul)), UnixSocket.connect(invalid))
    }

    @Test
    fun `a socket file nobody listens on any more is refused and not a missing socket`() = runBlocking<Unit> {
        server.close()

        assertEquals(Err(SocketError.Refused(path)), UnixSocket.connect(path))
    }

    @Test
    fun `a socket this user may not connect to is Denied and not a refused one`() = runBlocking<Unit> {
        Files.setPosixFilePermissions(nioPath, emptySet())

        assertEquals(Err(SocketError.Denied(path)), UnixSocket.connect(path))
    }

    @Test
    fun `ktor is not on the JVM's classpath`() {
        assertFailsWith<ClassNotFoundException> { Class.forName("io.ktor.network.sockets.Socket") }
    }
}
