package com.fromwau.kern.fs

import com.fromwau.kern.fs.test.mkfifo
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.assertError
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.result.map
import com.fromwau.kern.test.support.io
import java.io.RandomAccessFile
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.channels.ServerSocketChannel
import java.nio.file.Files
import java.nio.file.Paths
import java.nio.file.attribute.PosixFilePermissions
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.fail
import kotlinx.io.files.SystemFileSystem
import org.junit.jupiter.api.Assumptions.assumeTrue

class StreamReadsJvmTest {
    private val dir = newTempDir()
    private val fifo = dir / "pipe"
    private val device = Path("/dev/null")

    @AfterTest
    fun cleanUp() {
        dir.deleteTree()
    }

    private fun makeFifo() {
        assumeTrue(hasUnixView, "no unix attributes to tell a FIFO by")
        assumeTrue(fifo.mkfifo() is Result.Success, "no mkfifo")
    }

    /** What [read] answers while another thread writes [bytes] into the FIFO and closes it. */
    private fun <T> readWhileWriting(
        bytes: ByteArray,
        read: () -> T,
    ): T {
        // Daemon threads and bounded joins keep a read that never ends from hanging the test run.
        val writing = thread(isDaemon = true) {
            Files.newOutputStream(Paths.get(fifo.toString())).use { it.write(bytes) }
        }
        var answer: kotlin.Result<T>? = null
        val reader = thread(isDaemon = true) { answer = runCatching(read) }
        reader.join(FIFO_WAIT_MILLIS)
        if (reader.isAlive) fail("the read of the FIFO never ended")
        writing.join(FIFO_WAIT_MILLIS)
        return answer!!.getOrThrow()
    }

    @Test
    fun `a FIFO read with streams is read to the end its writer closes`() {
        makeFifo()

        val read = readWhileWriting("port = 1".encodeToByteArray()) { fifo.readText(streams = true) }

        assertEquals(Ok("port = 1"), read)
    }

    @Test
    fun `a FIFO read with streams and trusted is read when nobody else may change it or its folder`() {
        makeFifo()

        val read = readWhileWriting("ok".encodeToByteArray()) { fifo.readText(trusted = true, streams = true) }

        assertEquals(Ok("ok"), read)
    }

    @Test
    fun `a FIFO read with streams is TooLarge once more than maxBytes arrive`() {
        makeFifo()

        val read = readWhileWriting(ByteArray(64)) { fifo.readBytes(maxBytes = 8, streams = true) }

        assertEquals(Err(FileError.TooLarge(fifo, 8, 9)), read)
    }

    @Test
    fun `a FIFO read with streams and trusted is Refused once its writer came when others may write it`() {
        makeFifo()
        Files.setPosixFilePermissions(Paths.get(fifo.toString()), PosixFilePermissions.fromString("rw-rw--w-"))

        val read = readWhileWriting(ByteArray(0)) { fifo.readBytes(trusted = true, streams = true) }

        val refused = read.assertError<FileError.Refused>()
        assertEquals(RefusedBecause.OthersMayWrite, refused.why)
        assertEquals(fifo, refused.asked)
    }

    @Test
    fun `a FIFO read with streams and a negative maxBytes is TooLarge even when nothing comes`() {
        makeFifo()

        // The read gives up before reading, so a byte written after it closes would fail the writer with a broken pipe.
        val read = readWhileWriting(ByteArray(0)) { fifo.readBytes(maxBytes = -5, streams = true) }

        assertEquals(Err(FileError.TooLarge(fifo, -5, 0)), read)
    }

    @Test
    fun `a character device read with streams reads what it gives`() {
        assumeTrue(hasUnixView, "no unix attributes to tell a device by")

        assertContentEquals(ByteArray(0), device.readBytes(streams = true).assertSuccess())
    }

    @Test
    fun `a FIFO and a device are NotRegularFile without streams`() {
        makeFifo()

        assertEquals(Err(FileError.NotRegularFile(fifo, FileType.Fifo)), fifo.readText())
        assertEquals(Err(FileError.NotRegularFile(device, FileType.CharacterDevice)), device.readBytes())
    }

    @Test
    fun `a folder and a socket are NotRegularFile with streams`() {
        assumeTrue(hasUnixView, "no unix attributes to tell a socket by")
        val socket = dir / "sock"
        ServerSocketChannel
            .open(StandardProtocolFamily.UNIX)
            .use { it.bind(UnixDomainSocketAddress.of(socket.toString())) }

        assertEquals(Err(FileError.NotRegularFile(dir, FileType.Directory)), dir.readText(streams = true))
        assertEquals(Err(FileError.NotRegularFile(socket, FileType.Socket)), socket.readText(streams = true))
    }

    @Test
    fun `a block device is NotRegularFile with streams`() {
        val block = firstBlockDevice().also { assumeTrue(it != null, "no block device in /dev to read") } ?: return

        assertEquals(Err(FileError.NotRegularFile(block, FileType.BlockDevice)), block.readBytes(streams = true))
    }

    @Test
    fun `a FIFO opened with streams hands out its lines as they come`() {
        makeFifo()
        val read = readWhileWriting("one\r\ntwo\nlast".encodeToByteArray()) {
            fifo.openRead(streams = true).map { file -> file.use { it.lines().toList() } }
        }

        assertEquals(Ok(listOf(Ok("one"), Ok("two"), Ok("last"))), read)
    }

    @Test
    fun `a writer opens a FIFO with streams and reads its prefix`() {
        makeFifo()
        val writer = dir.writer().assertSuccess()

        val read = readWhileWriting("abcdef".encodeToByteArray()) { writer.readPrefix("pipe", 4, streams = true) }
        writer.close()

        assertEquals("abcd", read.assertSuccess().decodeToString())
    }

    @Test
    fun `a FIFO and a device are NotRegularFile to openRead and readPrefix without streams`() {
        makeFifo()

        assertEquals(Err(FileError.NotRegularFile(fifo, FileType.Fifo)), fifo.openRead())
        assertEquals(Err(FileError.NotRegularFile(device, FileType.CharacterDevice)), device.readPrefix(4))
        assertEquals(Ok(0), device.openRead(streams = true).assertSuccess().use { it.read(ByteArray(4)) })
    }

    @Test
    fun `a writer reads a FIFO with streams`() {
        makeFifo()
        val writer = dir.writer().assertSuccess()

        val read = readWhileWriting("x".encodeToByteArray()) { writer.readText("pipe", streams = true) }
        writer.close()

        assertEquals(Ok("x"), read)
    }

    @Test
    fun `a writer read of a folder with streams is NotRegularFile`() {
        createDirectoriesRaw(dir / "folder")
        dir.writer().assertSuccess().use { writer ->
            val expected = Err(FileError.NotRegularFile(writer.root / "folder", FileType.Directory))
            assertEquals(expected, writer.readBytes("folder", streams = true))
        }
    }

    @Test
    fun `the terminal read with streams by a process without one is Inaccessible`() {
        val terminal = Path("/dev/tty")
        assumeTrue(SystemFileSystem.exists(terminal.io), "no /dev/tty")
        // Opens to the controlling terminal, so only a process without one sees the open fail.
        val hasTerminal = runCatching { RandomAccessFile(terminal.toString(), "r").close() }.isSuccess
        assumeTrue(!hasTerminal, "this process has a controlling terminal")

        val error = terminal.readBytes(streams = true).assertError<FileError.Inaccessible>()
        assertEquals(terminal, error.path)
    }

    private companion object {
        const val FIFO_WAIT_MILLIS = 5_000L
    }
}
