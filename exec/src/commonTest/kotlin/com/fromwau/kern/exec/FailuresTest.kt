package com.fromwau.kern.exec

import com.fromwau.kern.host.Errno
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import kotlin.test.Test
import kotlin.test.assertEquals

class FailuresTest {
    @Test
    fun `a kill of a group already gone stopped it`() {
        assertEquals(Ok(Unit), stopResult(4242, 0))
        assertEquals(Ok(Unit), stopResult(4242, Errno.ESRCH.linux))
    }

    @Test
    fun `a kill refused for an unknown signal or a process this user may not signal is StopFailed with its cause`() {
        assertEquals(
            Err(ExecError.StopFailed(4242, SystemCause.InvalidInput, Errno.EINVAL.linux)),
            stopResult(4242, Errno.EINVAL.linux),
        )
        assertEquals(
            Err(ExecError.StopFailed(4242, SystemCause.Denied, Errno.EPERM.linux)),
            stopResult(4242, Errno.EPERM.linux),
        )
    }

    @Test
    fun `an errno kern does not name keeps its number beside Other`() =
        assertEquals(Err(ExecError.StopFailed(1, SystemCause.Other, 1234)), stopResult(1, 1234))

    @Test
    fun `a start refused at a limit on processes is StartFailed for NoResources`() {
        val command = Command(listOf("make"))

        val refused = command.startFailed(Errno.EAGAIN.linux)

        assertEquals(ExecError.StartFailed(listOf("make"), SystemCause.NoResources, Errno.EAGAIN.linux), refused)
    }
}
