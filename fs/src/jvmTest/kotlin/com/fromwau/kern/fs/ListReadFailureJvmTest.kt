package com.fromwau.kern.fs

import com.fromwau.kern.host.Errno
import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.host.hostOs
import com.fromwau.kern.result.assertError
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.test.support.linuxNumber
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.jupiter.api.Assumptions.assumeTrue

class ListReadFailureJvmTest {
    private val dir = newTempDir()

    @AfterTest
    fun cleanUp() {
        dir.deleteTree()
    }

    @Test
    fun `a folder read that fails partway is Inaccessible with its cause`() {
        assumeTrue(hostOs == HostOs.Linux, "these are Linux's calls")
        for (name in listOf("a.txt", "b.txt", "c.txt")) (dir / name).writeRaw(name)
        var reads = 0
        // Three entries, `.` and `..` among them, then a failure.
        val failing = LinuxPosixCalls { stream ->
            if (++reads <= 3) stream.read() else FolderRead.Failed(Errno.EIO.linuxNumber)
        }

        val refused = dir.listWith(PosixFileCalls { failing }).assertError<FileError.Inaccessible>()

        assertEquals(dir, refused.path)
        assertEquals(SystemCause.InputOutput, refused.cause)
    }

    @Test
    fun `a folder read to its end lists every entry`() {
        for (name in listOf("a.txt", "b.txt", "c.txt")) (dir / name).writeRaw(name)

        val listed = dir.listWith(fileCalls).assertSuccess()

        assertEquals(listOf("a.txt", "b.txt", "c.txt"), listed.map { it.nameOrEmpty().toString() })
    }
}
