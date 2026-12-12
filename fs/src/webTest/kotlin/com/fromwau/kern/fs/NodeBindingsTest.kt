@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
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
    fun `bytes cross into a Buffer and back unchanged`() {
        val bytes = ByteArray(BYTE_VALUES) { it.toByte() }
        val back = ByteArray(BYTE_VALUES + 2)

        bytes.toNodeBuffer(from = 1, to = BYTE_VALUES).copyInto(back, at = 2, count = BYTE_VALUES - 1)

        assertContentEquals(bytes.copyOfRange(1, BYTE_VALUES), back.copyOfRange(2, BYTE_VALUES + 1))
    }

    @Test
    fun `a name that is not UTF-8 is listed with the replacement character and found at no path as elsewhere`() {
        nodeWriteFileWithByte(dir.toString(), prefix = "a", byte = 0xFF, suffix = "b")
        val listed = Path(dir, "a\uFFFDb")

        assertEquals(Ok(listOf(listed)), dir.list())
        assertEquals(Err(FileError.NotFound(listed)), listed.info())
        val gone = WalkEntry.Skipped(listed, Path(listed.name), WalkSkip.Gone)
        assertEquals(listOf(Ok(gone)), dir.walkTopDown().assertSuccess().toList())
    }

    @Test
    fun `lockf through node ffi keeps another process out until it is released`() {
        val file = Path(dir, "app.lock")
        val flags = nodeFs.constants.O_RDWR or nodeFs.constants.O_CREAT
        val fd = nodeCall(file) { nodeFs.openSync(file.toString(), flags, 0b110_100_100) }
        try {
            assertEquals(0, nodeLibc.lockf(fd, Lockf.TestAndLock.command))
            assertEquals("busy", lockfInAnotherProcess(file.toString()))

            assertEquals(0, nodeLibc.lockf(fd, Lockf.Unlock.command))
            assertEquals("taken", lockfInAnotherProcess(file.toString()))
        } finally {
            nodeFs.closeSync(fd)
        }
    }
}

/** Linux's and macOS's `ENOENT`. */
private const val ENOENT = 2

private const val BYTE_VALUES = 256

private fun nodeMakeTempFolder(): String =
    js("process.getBuiltinModule('fs').mkdtempSync(process.getBuiltinModule('os').tmpdir() + '/kern-fs-node-')")

private fun nodeRemoveTree(path: String): Unit =
    js("process.getBuiltinModule('fs').rmSync(path, { recursive: true, force: true })")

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

/** "taken" or "busy", as a second Node process answers `lockf(F_TLOCK)` of [path], which it holds no lock on. */
private fun lockfInAnotherProcess(path: String): String = spawnNode(LOCKF_ONCE, path)

private const val LOCKF_ONCE = """
    const ffi = process.getBuiltinModule('node:ffi'), fs = process.getBuiltinModule('fs');
    const libc = process.platform === 'darwin' ? 'libSystem.B.dylib' : 'libc.so.6';
    const c = ffi.dlopen(libc, { lockf: { arguments: ['int32', 'int32', 'int64'], return: 'int32' } }).functions;
    process.stdout.write(c.lockf(fs.openSync(process.argv[1], 'r+'), 2, 0n) === 0 ? 'taken' : 'busy');
"""

private fun spawnNode(
    script: String,
    argument: String,
): String = js(
    "process.getBuiltinModule('child_process')" +
        ".spawnSync(process.execPath, ['-e', script, argument], { encoding: 'utf8', timeout: 20000 }).stdout",
)
