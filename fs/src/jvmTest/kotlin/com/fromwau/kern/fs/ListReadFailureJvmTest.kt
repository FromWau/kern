package com.fromwau.kern.fs

import com.fromwau.kern.host.Errno
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.result.assertError
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.test.support.linuxNumber
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

class ListReadFailureJvmTest {
    private val dir = newTempDir()

    @AfterTest
    fun cleanUp() {
        dir.deleteTree()
    }

    @Test
    fun `a folder read that fails partway is Inaccessible with its cause`() {
        for (name in listOf("a.txt", "b.txt", "c.txt")) (dir / name).writeRaw(name)
        val calls = FfmFiles.calls()
        var reads = 0
        // Three entries, `.` and `..` among them, then a failure.
        val failing = FfmFileCalls { stream ->
            if (++reads <= 3) calls.readEntry(stream) else FolderRead.Failed(Errno.EIO.linuxNumber)
        }

        val refused = dir.listWith(failing).assertError<FileError.Inaccessible>()

        assertEquals(dir, refused.path)
        assertEquals(SystemCause.InputOutput, refused.cause)
    }

    @Test
    fun `a folder read to its end lists every entry`() {
        for (name in listOf("a.txt", "b.txt", "c.txt")) (dir / name).writeRaw(name)

        val listed = dir.listWith(FfmFileCalls()).assertSuccess()

        assertEquals(listOf("a.txt", "b.txt", "c.txt"), listed.map { it.nameOrEmpty().toString() })
    }
}
