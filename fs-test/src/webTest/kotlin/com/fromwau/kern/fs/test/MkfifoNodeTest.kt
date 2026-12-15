package com.fromwau.kern.fs.test

import com.fromwau.kern.fs.FileError
import com.fromwau.kern.fs.NameProblem
import com.fromwau.kern.fs.deleteRecursively
import com.fromwau.kern.fs.list
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.OsString
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.result.errorOrNull
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class MkfifoNodeTest {
    private val dir = scratchDir()

    @AfterTest
    fun cleanUp() {
        dir.deleteRecursively().assertSuccess()
    }

    @Test
    fun `mkfifo with no mkfifo command to run is WriteFailed as Unsupported`() {
        val fifo = dir / "pipe"

        val failed = withEmptyPath { fifo.mkfifo() }

        assertEquals(SystemCause.Unsupported, assertIs<FileError.WriteFailed>(failed.errorOrNull()).cause)
    }

    @Test
    fun `mkfifo of a name not in UTF-8 is InvalidName NotUtf8 and makes nothing`() {
        val fifo = dir / OsString.fromEncodedBytesOrNull(byteArrayOf(0x61, 0xFF.toByte(), 0x62))!!

        assertEquals(Err(FileError.InvalidName(fifo, NameProblem.NotUtf8)), fifo.mkfifo())
        assertEquals(Ok(emptyList()), dir.list())
    }
}

private inline fun <T> withEmptyPath(block: () -> T): T {
    val path = swapPath("")
    try {
        return block()
    } finally {
        val _ = swapPath(path)
    }
}

/** Sets this process's `PATH` to [path], unset for null, and answers the one it had. */
private fun swapPath(path: String?): String? = js(
    """(() => {
        const was = process.env.PATH;
        if (path == null) delete process.env.PATH; else process.env.PATH = path;
        return was === undefined ? null : was;
    })()""",
)
