package com.fromwau.kern.fs

import com.fromwau.kern.host.Errno
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.host.valueHere
import com.fromwau.kern.path.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class NotUtf8ErrorsTest {
    private val path = Path("dir/name")

    private fun failure(
        errno: Errno,
        cause: SystemCause = errno.cause,
    ): OsCallFailure? = errno.valueHere()?.let { OsCallFailure(cause, path, "failed", it) }

    @Test
    fun `an EILSEQ at a path is InvalidName NotUtf8`() {
        val failure = failure(Errno.EILSEQ) ?: return
        assertEquals(FileError.InvalidName(path, NameProblem.NotUtf8), inaccessible(path, failure))
        assertEquals(FileError.InvalidName(path, NameProblem.NotUtf8), writeFailed(path, failure))
        assertEquals(FileError.InvalidName(path, NameProblem.NotUtf8), lockFailed(path, failure))
    }

    @Test
    fun `an EILSEQ while listing names the folder`() {
        val failure = failure(Errno.EILSEQ) ?: return
        assertEquals(FileError.UnlistableName(path), listFailed(path, failure))
    }

    @Test
    fun `another errno while listing stays Inaccessible`() {
        val failure = failure(Errno.ENOENT) ?: return
        assertIs<FileError.Inaccessible>(listFailed(path, failure))
    }
}
