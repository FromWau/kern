@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.fs

import com.fromwau.kern.fs.test.mkfifo
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.assertSuccess
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlinx.io.files.Path

class NodeBindingsTest {
    private val dir = Path(nodeMakeTempFolder())

    @AfterTest
    fun cleanUp() = nodeRemoveTree(dir.toString())

    @Test
    fun `lstat reads a file and a symlink as themselves`() {
        val file = Path(dir, "a.txt").also { nodeWriteFile(it.toString(), "abc") }
        val link = Path(dir, "link").symlinkHolding("a.txt")

        val stats = nodeCall(file) { nodeFs.lstatSync(file.toString(), bigintStats) }
        val linkStats = nodeCall(link) { nodeFs.lstatSync(link.toString(), bigintStats) }

        assertEquals(FileType.Regular, fileTypeOfMode(stats.mode.toLongBits().toInt()))
        assertEquals(3L, stats.size.toLongBits())
        assertEquals(FileType.Symlink, fileTypeOfMode(linkStats.mode.toLongBits().toInt()))
    }

    @Test
    fun `a failed Node call throws the cause and errno its code names`() {
        val missing = Path(dir, "missing")

        val failure = assertFailsWith<OsCallFailure> {
            nodeCall(missing) { nodeFs.lstatSync(missing.toString(), bigintStats) }
        }

        assertEquals(SystemCause.NotFound, failure.ioCause)
        assertEquals(ENOENT, failure.errno)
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
    fun `a name that is not UTF-8 lists and walks on Node as on the JVM and linuxX64`() {
        // Pins where Node stands today, not the contract: todo item 122 decides how such a name should read.
        nodeWriteFileWithByte(dir.toString(), prefix = "a", byte = 0xFF, suffix = "b")
        val listed = Path(dir, "a\uFFFDb")

        assertEquals(Ok(listOf(listed)), dir.list())
        assertEquals(Err(FileError.NotFound(listed)), listed.info())
        val gone = WalkEntry.Skipped(listed, Path(listed.name), WalkSkip.Gone)
        assertEquals(listOf(Ok(gone)), dir.walkTopDown().assertSuccess().toList())
    }

    @Test
    fun `the lock through node ffi keeps another process out until its descriptor closes`() {
        val file = Path(dir, "app.lock")
        val flags = nodeFs.constants.O_RDWR or nodeFs.constants.O_CREAT
        val fd = nodeCall(file) { nodeFs.openSync(file.toString(), flags, 0b110_100_100) }
        try {
            assertEquals(0, checkNotNull(nodeLibc.lock).tryLock(fd))
            assertEquals("busy", lockfInAnotherProcess(file.toString()))
        } finally {
            nodeFs.closeSync(fd)
        }
        assertEquals("taken", lockfInAnotherProcess(file.toString()))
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
