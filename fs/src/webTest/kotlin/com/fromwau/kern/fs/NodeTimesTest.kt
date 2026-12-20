@file:OptIn(ExperimentalWasmJsInterop::class, InternalKernApi::class)

package com.fromwau.kern.fs

import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.host.hostOs
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.toNodeBuffer
import com.fromwau.kern.text.InternalKernApi
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Instant

class NodeTimesTest {
    private val dir = Path(nodeOs.tmpdir(), "kern-times-${kotlin.random.Random.nextLong().toULong()}").also {
        nodeFs.mkdirSync(it.toNodeBuffer(), FOLDER_MODE)
    }

    @AfterTest
    fun cleanUp() {
        fileCalls.list(dir).forEach(::removeEntry)
        removeEntry(dir)
    }

    private fun newFile(name: String): Path = Path(dir, name).also {
        openFileSink(it, append = false, permissions = null, followLinks = true, newMode = NEW_FILE_MODE).close()
    }

    private val exact = Instant.fromEpochSeconds(1_796_000_000, 123_456_789)

    @Test
    fun `setLastModified reads back to the nanosecond and leaves the access time`() {
        if (hostOs != HostOs.Linux && hostOs != HostOs.Apple.MacOs) return
        val file = newFile("a.txt")
        val accessed = accessNanos(nodeFs, file.toString())

        setLastModified(file, exact)

        assertEquals(exact, fileInfoAt(file).modifiedAt)
        assertEquals(accessed, accessNanos(nodeFs, file.toString()))
    }

    @Test
    fun `an open file's modified time reads back to the nanosecond and leaves the access time`() {
        if (hostOs != HostOs.Linux && hostOs != HostOs.Apple.MacOs) return
        val file = newFile("b.txt")
        val accessed = accessNanos(nodeFs, file.toString())

        openFileSink(file, append = true, permissions = null, followLinks = true, newMode = NEW_FILE_MODE).use {
            it.setModifiedTime(exact)
        }

        assertEquals(exact, fileInfoAt(file).modifiedAt)
        assertEquals(accessed, accessNanos(nodeFs, file.toString()))
    }

    @Test
    fun `setLastModified of a missing path is NotFound`() {
        val missing = Path(dir, "missing")

        val failure = assertFailsWith<OsCallFailure> { setLastModified(missing, exact) }

        assertEquals(SystemCause.NotFound, failure.ioCause)
    }

    @Test
    fun `a failed time call on an open file is typed by its errno`() {
        if (hostOs != HostOs.Linux && hostOs != HostOs.Apple.MacOs) return
        val file = newFile("c.txt")
        val fd = nodeFs.openSync(file.toNodeBuffer(), nodeFs.constants.O_RDONLY, 0)
        nodeFs.closeSync(fd)

        val failure = assertFailsWith<OsCallFailure> { setModifiedAt(fd, file, exact) }

        assertEquals(SystemCause.BadDescriptor, failure.ioCause)
    }
}

private fun accessNanos(
    fs: NodeFs,
    path: String,
): String = js("fs.statSync(path, { bigint: true }).atimeNs.toString()")
