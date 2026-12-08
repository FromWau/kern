package com.fromwau.kern.fs.coroutines

import kotlin.test.Test
import kotlin.test.assertEquals

/** What both inotify bindings answer for a call's result and the errno it left. */
class InotifyCallsTest {
    private val why = { "why" }

    @Test
    fun `a watch added is Added and a refused one says why by its errno`() {
        assertEquals(AddedWatch.Added(3), addedWatch(3, 0, why))
        assertEquals(AddedWatch.Missing, addedWatch(-1, InotifyErrno.ENOENT.number, why))
        assertEquals(AddedWatch.Missing, addedWatch(-1, InotifyErrno.ENOTDIR.number, why))
        assertEquals(AddedWatch.LimitReached("why"), addedWatch(-1, InotifyErrno.ENOSPC.number, why))
        assertEquals(AddedWatch.Refused("why"), addedWatch(-1, EACCES, why))
    }

    @Test
    fun `a watch on a path whose links go round is Missing as for a dangling link`() {
        // ELOOP's Linux number on every architecture kern builds for.
        assertEquals(AddedWatch.Missing, addedWatch(-1, 40, why))
    }

    @Test
    fun `a wait is Ready for events alone and Quiet when woken or interrupted`() {
        assertEquals(InotifyWait.Ready, inotifyWait(ready = 1, wakeRevents = 0, errno = 0))
        assertEquals(InotifyWait.Quiet, inotifyWait(ready = 1, wakeRevents = 1, errno = 0))
        assertEquals(InotifyWait.Quiet, inotifyWait(ready = 0, wakeRevents = 0, errno = 0))
        assertEquals(InotifyWait.Quiet, inotifyWait(ready = -1, wakeRevents = 0, errno = InotifyErrno.EINTR.number))
        assertEquals(InotifyWait.Failed, inotifyWait(ready = -1, wakeRevents = 0, errno = EBADF))
    }

    @Test
    fun `a read with nothing yet or interrupted is empty and any other failure is none`() {
        assertEquals(emptyList(), failedRead(InotifyErrno.EAGAIN.number))
        assertEquals(emptyList(), failedRead(InotifyErrno.EINTR.number))
        assertEquals(null, failedRead(EBADF))
    }

    private companion object {
        const val EACCES = 13
        const val EBADF = 9
    }
}
