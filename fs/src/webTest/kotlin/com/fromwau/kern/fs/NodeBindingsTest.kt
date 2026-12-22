@file:OptIn(ExperimentalWasmJsInterop::class, InternalKernApi::class)

package com.fromwau.kern.fs

import com.fromwau.kern.fs.test.mkfifo
import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.host.hostOs
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.copyInto
import com.fromwau.kern.path.toNodeBuffer
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.text.InternalKernApi
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class NodeBindingsTest {
    private val dir = Path(nodeMakeTempFolder())

    @AfterTest
    fun cleanUp() = nodeRemoveTree(dir.toString())

    @Test
    fun `lstat reads a file and a symlink as themselves`() {
        val file = Path(dir, "a.txt").also { nodeWriteFile(it.toString(), "abc") }
        val link = Path(dir, "link").symlinkHolding("a.txt")

        val stats = nodeCall(file) { nodeFs.lstatSync(file.toNodeBuffer(), bigintStats) }
        val linkStats = nodeCall(link) { nodeFs.lstatSync(link.toNodeBuffer(), bigintStats) }

        assertEquals(FileType.Regular, fileTypeOfMode(stats.mode.toLongBits().toInt()))
        assertEquals(3L, stats.size.toLongBits())
        assertEquals(FileType.Symlink, fileTypeOfMode(linkStats.mode.toLongBits().toInt()))
    }

    @Test
    fun `a failed Node call throws the cause and errno its code names`() {
        val missing = Path(dir, "missing")

        val failure = assertFailsWith<OsCallFailure> {
            nodeCall(missing) { nodeFs.lstatSync(missing.toNodeBuffer(), bigintStats) }
        }

        assertEquals(SystemCause.NotFound, failure.ioCause)
        // libuv's errno on Windows is a number of its own, which no C errno names.
        assertEquals(if (hostOs == HostOs.Windows) null else ENOENT, failure.errno)
    }

    @Test
    fun `a Node call the permission model refuses is Denied`() {
        val file = Path(dir, "a.txt")

        val failure = assertFailsWith<OsCallFailure> { nodeCall(file) { throwAccessDenied(file.toString()) } }

        assertEquals(SystemCause.Denied, failure.ioCause)
    }

    @Test
    fun `a write-only open of a FIFO no one reads is NotRegularFile`() {
        val fifo = Path(dir, "pipe")
        if (fifo.mkfifo() !is Result.Success) return println("skipped: no FIFO here (Windows, or no mkfifo)")

        val failure = assertFailsWith<NotRegularFileFailure> {
            openFileSink(fifo, append = true, permissions = null, followLinks = true, newMode = NEW_FILE_MODE)
        }

        assertEquals(FileType.Fifo, failure.type)
    }

    @Test
    fun `bytes cross into a Buffer and back unchanged`() {
        val bytes = ByteArray(BYTE_VALUES) { it.toByte() }
        val back = ByteArray(BYTE_VALUES + 2)

        bytes.toNodeBuffer(from = 1, to = BYTE_VALUES).copyInto(back, at = 2, count = BYTE_VALUES - 1)

        assertContentEquals(bytes.copyOfRange(1, BYTE_VALUES), back.copyOfRange(2, BYTE_VALUES + 1))
    }

    @Test
    fun `a name that is not UTF-8 lists and walks on Node by its bytes`() {
        if (onlyUtf8NamesHere) return println(ONLY_UTF8_NAMES)
        if (testHostOs == HostOs.Windows) return println("skipped: a Windows host names files in UTF-16, not bytes")
        nodeWriteFileWithByte(dir.toString(), prefix = "a", byte = 0xFF, suffix = "b")
        val listed = dir / OsString.fromEncodedBytesOrNull(byteArrayOf(0x61, 0xFF.toByte(), 0x62))!!

        assertEquals(Ok(listOf(listed)), dir.list())
        assertEquals(FileType.Regular, listed.info().assertSuccess().type)
        val walked = dir.walkTopDown()
            .assertSuccess()
            .map { it.assertSuccess() }
            .toList()
        assertEquals(1, walked.count { it is WalkEntry.File && it.path == listed })
        assertEquals(emptyList(), walked.filterIsInstance<WalkEntry.Skipped>())
        assertEquals(Ok(listed), listed.realPath())
        val link = dir / "link"
        assertEquals(Ok(Unit), link.createSymlink(listed))
        assertEquals(Ok(listed), link.readSymlink())
    }

    @Test
    fun `an empty folder lists no names`() {
        assertEquals(Ok(emptyList()), dir.list())
    }

    @Test
    fun `a name not in UTF-8 round trips on Node`() = nonUtf8RoundTrip(newTempDir())

    @Test
    fun `the lock through node ffi keeps another process out until it is let go`() {
        val file = Path(dir, "app.lock")
        val flags = nodeFs.constants.O_RDWR or nodeFs.constants.O_CREAT
        val fd = nodeCall(file) { nodeFs.openSync(file.toNodeBuffer(), flags, 0b110_100_100) }
        val windows = hostOs == HostOs.Windows
        try {
            val taken = if (windows) nodeWindows.tryLock(fd) else checkNotNull(nodeLibc.lock).tryLock(fd)
            assertEquals(0, taken)
            assertEquals("busy", lockInAnotherProcess(file.toString()))
        } finally {
            // Windows frees a lock left at close only when it gets to it, so kern lets go of it first.
            if (windows) assertEquals(0, nodeWindows.unlock(fd))
            nodeFs.closeSync(fd)
        }
        assertEquals("taken", lockInAnotherProcess(file.toString()))
    }
}

/** Linux's and macOS's `ENOENT`. */
private const val ENOENT = 2

private const val BYTE_VALUES = 256

private fun nodeWriteFile(
    path: String,
    text: String,
): Unit = js("process.getBuiltinModule('fs').writeFileSync(path, text)")

/** Writes a file in [folder] named [prefix], the single [byte], then [suffix], so its name need not be UTF-8. */
private fun nodeWriteFileWithByte(
    folder: String,
    prefix: String,
    byte: Int,
    suffix: String,
): Unit = js(
    "process.getBuiltinModule('fs').writeFileSync(" +
        "Buffer.concat([Buffer.from(folder + '/' + prefix), Buffer.from([byte]), Buffer.from(suffix)]), 'x')",
)

// What Node throws under --permission for a call it refuses: an Error with this code and no errno.
private fun throwAccessDenied(path: String): Unit = js(
    """(() => {
        const e = new Error('Access to this API has been restricted');
        e.code = 'ERR_ACCESS_DENIED';
        e.permission = 'FileSystemWrite';
        e.resource = path;
        throw e;
    })()""",
)
