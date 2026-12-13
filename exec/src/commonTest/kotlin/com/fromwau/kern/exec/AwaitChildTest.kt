package com.fromwau.kern.exec

import com.fromwau.kern.host.Errno
import com.fromwau.kern.test.support.linuxNumber
import kotlin.test.Test
import kotlin.test.assertEquals

class AwaitChildTest {
    private val pid = 42
    private val pidfd = 7
    private val exited = Waited.Ended(WaitNumber.CLD_EXITED.linux, 0)
    private val byPidfd = FakeCall.Waitid(WaitNumber.P_PIDFD.linux, pidfd, WaitNumber.WEXITED.linux)
    private val byPid = FakeCall.Waitid(WaitNumber.P_PID.linux, pid, WaitNumber.WEXITED.linux)

    @Test
    fun `waits by pidfd when there is one`() {
        val calls = FakeChildCalls(exited)

        assertEquals(exited, calls.awaitChild(pidfd, pid, keep = false))
        assertEquals(listOf<FakeCall>(byPidfd), calls.calls)
    }

    @Test
    fun `waits by pid without a pidfd`() {
        val calls = FakeChildCalls(exited)

        assertEquals(exited, calls.awaitChild(pidfd = -1, pid, keep = false))
        assertEquals(listOf<FakeCall>(byPid), calls.calls)
    }

    @Test
    fun `keep waits without reaping`() {
        val calls = FakeChildCalls(exited)

        val _ = calls.awaitChild(pidfd, pid, keep = true)
        val options = WaitNumber.WEXITED.linux or WaitNumber.WNOWAIT.linux
        assertEquals(listOf<FakeCall>(byPidfd.copy(options = options)), calls.calls)
    }

    @Test
    fun `a pidfd the kernel cannot wait on falls back to the pid for good`() {
        val calls = FakeChildCalls(failed(Errno.EINVAL), failed(Errno.EINTR), exited)

        assertEquals(exited, calls.awaitChild(pidfd, pid, keep = false))
        assertEquals(listOf<FakeCall>(byPidfd, byPid, byPid), calls.calls)
    }

    @Test
    fun `EINVAL from a wait by pid is the answer`() {
        val calls = FakeChildCalls(failed(Errno.EINVAL))

        assertEquals(failed(Errno.EINVAL), calls.awaitChild(pidfd = -1, pid, keep = false))
        assertEquals(listOf<FakeCall>(byPid), calls.calls)
    }

    @Test
    fun `a wait a signal interrupted is asked again the same way`() {
        val calls = FakeChildCalls(failed(Errno.EINTR), failed(Errno.EINTR), exited)

        assertEquals(exited, calls.awaitChild(pidfd, pid, keep = false))
        assertEquals(listOf<FakeCall>(byPidfd, byPidfd, byPidfd), calls.calls)
    }

    @Test
    fun `any other failure is the answer`() {
        val calls = FakeChildCalls(failed(Errno.ECHILD))

        assertEquals(failed(Errno.ECHILD), calls.awaitChild(pidfd, pid, keep = true))
        assertEquals(1, calls.calls.size)
    }

    @Test
    fun `a child that exited ends with its exit status`() {
        assertEquals(3, Waited.Ended(WaitNumber.CLD_EXITED.linux, 3).exitCode)
    }

    @Test
    fun `a child a signal killed ends with 128 plus the signal`() {
        val cldKilled = 2

        assertEquals(137, Waited.Ended(cldKilled, Signal.Kill.number).exitCode)
    }

    private fun failed(errno: Errno) = Waited.Failed(errno.linuxNumber)
}
