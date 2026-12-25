package com.fromwau.kern.fs

import com.fromwau.kern.host.Errno
import com.fromwau.kern.host.valueHere
import com.fromwau.kern.path.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class RenameNoReplacePosixTest {
    private val about = Path("/kern-test/stage")

    private fun failureOf(errno: Errno): NoReplaceRename {
        val number = errno.valueHere()!!
        return noReplaceFailure(number) { errnoFailure(about, number) }
    }

    @Test
    fun `EEXIST from an exclusive rename is TargetTaken`() {
        assertEquals(NoReplaceRename.TargetTaken, failureOf(Errno.EEXIST))
    }

    @Test
    fun `ENOSYS and ENOTSUP from an exclusive rename are Unavailable`() {
        assertEquals(NoReplaceRename.Unavailable, failureOf(Errno.ENOSYS))
        assertEquals(NoReplaceRename.Unavailable, failureOf(Errno.ENOTSUP))
    }

    @Test
    fun `any other errno from an exclusive rename is Failed with it`() {
        val failed = assertIs<NoReplaceRename.Failed>(failureOf(Errno.EACCES))

        assertEquals(Errno.EACCES.valueHere(), assertIs<OsCallFailure>(failed.failure).errno)
    }
}
