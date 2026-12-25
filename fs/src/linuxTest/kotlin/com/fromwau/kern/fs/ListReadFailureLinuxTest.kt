@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.result.assertError
import com.fromwau.kern.result.assertSuccess
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.cinterop.ExperimentalForeignApi
import platform.posix.EIO
import platform.posix.readdir
import platform.posix.set_posix_errno

class ListReadFailureLinuxTest {
    private val dir = newTempDir()

    @AfterTest
    fun cleanUp() {
        dir.deleteTree()
    }

    @Test
    fun `a folder read that fails partway is Inaccessible with its cause`() {
        for (name in listOf("a.txt", "b.txt", "c.txt")) (dir / name).writeRaw(name)
        var reads = 0
        val failing = NativePosixCalls { stream ->
            // Three entries, `.` and `..` among them, then a failure.
            if (++reads <= 3) {
                readdir(stream)
            } else {
                set_posix_errno(EIO)
                null
            }
        }

        val refused = dir.listWith(PosixFileCalls(failing)).assertError<FileError.Inaccessible>()

        assertEquals(dir, refused.path)
        assertEquals(SystemCause.InputOutput, refused.cause)
    }

    @Test
    fun `a folder read to its end lists every entry`() {
        for (name in listOf("a.txt", "b.txt", "c.txt")) (dir / name).writeRaw(name)

        val listed = dir.listWith(PosixFileCalls()).assertSuccess()

        assertEquals(listOf("a.txt", "b.txt", "c.txt"), listed.map { it.nameOrEmpty().toString() })
    }
}
