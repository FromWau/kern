package com.fromwau.kern.socket

import com.fromwau.kern.fs.createDirectories
import com.fromwau.kern.fs.deleteRecursively
import com.fromwau.kern.fs.test.scratchDir
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.assertSuccess
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.set
import kotlinx.cinterop.sizeOf
import kotlinx.coroutines.runBlocking
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.encodedBytes
import platform.posix.AF_UNIX
import platform.posix.SOCK_STREAM
import platform.posix.bind
import platform.posix.chmod
import platform.posix.close
import platform.posix.getuid
import platform.linux.sockaddr_un
import platform.posix.socket
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Connections the system refuses: a socket file whose server died, made with libc since this module's own server
 * removes its file as it closes, and one this user may not connect to; and a listen where this user may not.
 */
@OptIn(ExperimentalForeignApi::class)
class RefusedTest {
    private val scratch = scratchDir()
    private val path = Path(scratch, "dead")

    @AfterTest
    fun tearDown() {
        scratch.deleteRecursively().assertSuccess()
    }

    @Test
    fun `a socket file nobody listens on any more is refused`() = runBlocking<Unit> {
        val fd = socket(AF_UNIX, SOCK_STREAM, 0)
        memScoped {
            val address = alloc<sockaddr_un>()
            address.sun_family = AF_UNIX.convert()
            path.encodedBytes().forEachIndexed { index, byte -> address.sun_path[index] = byte }
            assertEquals(0, bind(fd, address.ptr.reinterpret(), sizeOf<sockaddr_un>().convert()))
        }
        close(fd)

        assertEquals(Err(SocketError.Refused(path)), UnixSocket.connect(path))
    }

    @Test
    fun `a socket this user may not connect to is Denied`() = runBlocking<Unit> {
        UnixSocketServer.listen(path).assertSuccess().use {
            assertEquals(0, chmod(path.toString(), 0u))

            assertEquals(Err(SocketError.Denied(path)), UnixSocket.connect(path))
        }
    }

    @Test
    fun `a connect through a folder this user may not search is Denied and not NotFound`() = runBlocking<Unit> {
        // Root searches any folder, so there is nothing to refuse.
        if (getuid() == 0u) return@runBlocking
        val folder = Path(scratch, "shut")
        folder.createDirectories().assertSuccess()
        val inFolder = Path(folder, "server")
        UnixSocketServer.listen(inFolder).assertSuccess().use {
            assertEquals(0, chmod(folder.toString(), READ_AND_WRITE))
            try {
                assertEquals(Err(SocketError.Denied(inFolder)), UnixSocket.connect(inFolder))
            } finally {
                chmod(folder.toString(), ALL_FOR_OWNER)
            }
        }
    }

    @Test
    fun `a listen in a folder this user may not write to is Denied`() = runBlocking<Unit> {
        val folder = Path(scratch, "read-only")
        folder.createDirectories().assertSuccess()
        assertEquals(0, chmod(folder.toString(), READ_AND_SEARCH))
        val inFolder = Path(folder, "server")

        assertEquals(Err(ListenError.Denied(inFolder)), UnixSocketServer.listen(inFolder))
    }

    private companion object {
        // 0555: everyone may list and enter the folder, nobody may add to it.
        const val READ_AND_SEARCH = 0x16du

        // 0600: the owner may list and change the folder, but not reach what is in it.
        const val READ_AND_WRITE = 0x180u

        // 0700.
        const val ALL_FOR_OWNER = 0x1c0u
    }
}
