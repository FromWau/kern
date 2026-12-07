package com.fromwau.kern.socket

import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What both socket bindings answer for the errno a failed call left. */
class SocketErrnoTest {
    private val reason = { errno: Int -> "reason $errno" }

    @Test
    fun `a connect waits out a full backlog and gives up refused or missing or failed`() {
        assertEquals(FailedConnect.BacklogFull, failedConnect(Errno.EAGAIN.number, PATH, reason))
        assertEquals(
            FailedConnect.GaveUp(SocketError.Refused(PATH)),
            failedConnect(Errno.ECONNREFUSED.number, PATH, reason),
        )
        assertEquals(FailedConnect.GaveUp(SocketError.NotFound(PATH)), failedConnect(Errno.ENOENT.number, PATH, reason))
        assertEquals(FailedConnect.GaveUp(SocketError.Failed("reason $EACCES")), failedConnect(EACCES, PATH, reason))
    }

    @Test
    fun `a listen on a taken path is InUse and any other failure says why`() {
        assertEquals(ListenError.InUse(PATH), failedListen(Errno.EADDRINUSE.number, PATH, reason))
        assertEquals(ListenError.Failed("reason $EACCES"), failedListen(EACCES, PATH, reason))
    }

    @Test
    fun `a receive with nothing yet is NothingYet and any other failure is HungUp`() {
        assertEquals(Received.NothingYet, failedReceive(Errno.EAGAIN.number))
        assertEquals(Received.HungUp, failedReceive(Errno.ECONNRESET.number))
        assertEquals(Received.HungUp, failedReceive(EBADF))
    }

    @Test
    fun `a send with no room yet is NothingYet and a gone peer is Closed`() {
        assertEquals(Sent.NothingYet, failedSend(Errno.EAGAIN.number, reason))
        assertEquals(Sent.Failed(SocketError.Closed), failedSend(Errno.EPIPE.number, reason))
        assertEquals(Sent.Failed(SocketError.Closed), failedSend(Errno.ECONNRESET.number, reason))
        assertEquals(Sent.Failed(SocketError.Failed("reason $EBADF")), failedSend(EBADF, reason))
    }

    @Test
    fun `an accept is tried again when interrupted and waits when no client is there`() {
        assertEquals(FailedAccept.Interrupted, failedAccept(Errno.EINTR.number, reason))
        assertEquals(FailedAccept.NothingYet, failedAccept(Errno.EAGAIN.number, reason))
        assertEquals(FailedAccept.GaveUp(SocketError.Failed("reason $EBADF")), failedAccept(EBADF, reason))
    }

    @Test
    fun `an interrupted poll wait reports no events and any other failure names epoll_wait`() {
        assertEquals(Ok(emptyList()), failedPollWait(Errno.EINTR.number, reason))
        assertEquals(Err(SocketError.Failed("epoll_wait: reason $EBADF")), failedPollWait(EBADF, reason))
    }

    @Test
    fun `only EINTR makes a call again`() {
        assertTrue(interrupted(Errno.EINTR.number))
        assertFalse(interrupted(Errno.EAGAIN.number))
    }

    private companion object {
        const val PATH = "/run/app.sock"
        const val EBADF = 9
        const val EACCES = 13
    }
}
