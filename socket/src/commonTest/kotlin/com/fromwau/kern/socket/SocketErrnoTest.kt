package com.fromwau.kern.socket

import com.fromwau.kern.fs.FileType
import com.fromwau.kern.host.Errno
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What both socket bindings answer for the errno a failed call left. */
class SocketErrnoTest {
    @Test
    fun `a connect waits out a full backlog and gives up refused or missing or denied`() {
        assertEquals(FailedConnect.BacklogFull, failedConnect(Errno.EAGAIN.linux, PATH))
        assertEquals(FailedConnect.GaveUp(SocketError.Refused(PATH)), failedConnect(Errno.ECONNREFUSED.linux, PATH))
        assertEquals(FailedConnect.GaveUp(SocketError.NotFound(PATH)), failedConnect(Errno.ENOENT.linux, PATH))
        assertEquals(FailedConnect.GaveUp(SocketError.NotFound(PATH)), failedConnect(Errno.ENOTDIR.linux, PATH))
        assertEquals(FailedConnect.GaveUp(SocketError.Denied(PATH)), failedConnect(Errno.EACCES.linux, PATH))
        assertEquals(FailedConnect.GaveUp(SocketError.Denied(PATH)), failedConnect(Errno.EPERM.linux, PATH))
    }

    @Test
    fun `any other connect failure names connect its cause and its errno`() {
        assertEquals(
            FailedConnect.GaveUp(SocketError.Failed(SocketCall.Connect, SystemCause.Loop, Errno.ELOOP.linux)),
            failedConnect(Errno.ELOOP.linux, PATH),
        )
        assertEquals(
            FailedConnect.GaveUp(SocketError.Failed(SocketCall.Connect, SystemCause.Other, EPROTOTYPE)),
            failedConnect(EPROTOTYPE, PATH),
        )
    }

    @Test
    fun `a bind in a missing folder is NotFound and in a folder this user may not write is Denied`() {
        assertEquals(ListenError.NotFound(PATH), failedBind(Errno.ENOENT.linux, PATH))
        assertEquals(ListenError.NotFound(PATH), failedBind(Errno.ENOTDIR.linux, PATH))
        assertEquals(ListenError.Denied(PATH), failedBind(Errno.EACCES.linux, PATH))
        assertEquals(ListenError.PathTooLong(PATH), failedBind(Errno.ENAMETOOLONG.linux, PATH))
    }

    @Test
    fun `a bind where something is in the way is AlreadyExists and Other once that is gone`() {
        assertEquals(ListenError.AlreadyExists(PATH, FileType.Other), failedBind(Errno.EADDRINUSE.linux, PATH))
    }

    @Test
    fun `any other bind failure names bind its cause and its errno`() {
        assertEquals(
            ListenError.Failed(SocketCall.Bind, SystemCause.ReadOnly, Errno.EROFS.linux),
            failedBind(Errno.EROFS.linux, PATH),
        )
    }

    @Test
    fun `a receive with nothing yet is NothingYet a reset is HungUp and any other failure names recvmsg`() {
        assertEquals(Received.NothingYet, failedReceive(Errno.EAGAIN.linux))
        assertEquals(Received.HungUp, failedReceive(Errno.ECONNRESET.linux))
        assertEquals(
            Received.Failed(SocketError.Failed(SocketCall.Receive, SystemCause.BadDescriptor, Errno.EBADF.linux)),
            failedReceive(Errno.EBADF.linux),
        )
        assertEquals(
            Received.Failed(SocketError.Failed(SocketCall.Receive, SystemCause.NoResources, Errno.ENOMEM.linux)),
            failedReceive(Errno.ENOMEM.linux),
        )
    }

    @Test
    fun `a send with no room yet is NothingYet and a gone peer is Closed`() {
        assertEquals(Sent.NothingYet, failedSend(Errno.EAGAIN.linux))
        assertEquals(Sent.Failed(SocketError.Closed), failedSend(Errno.EPIPE.linux))
        assertEquals(Sent.Failed(SocketError.Closed), failedSend(Errno.ECONNRESET.linux))
    }

    @Test
    fun `any other send failure names sendmsg its cause and its errno`() {
        assertEquals(
            Sent.Failed(SocketError.Failed(SocketCall.Send, SystemCause.BadDescriptor, Errno.EBADF.linux)),
            failedSend(Errno.EBADF.linux),
        )
        assertEquals(
            Sent.Failed(SocketError.Failed(SocketCall.Send, SystemCause.Other, ETOOMANYREFS)),
            failedSend(ETOOMANYREFS),
        )
    }

    @Test
    fun `an accept is tried again when interrupted and waits when no client is there`() {
        assertEquals(FailedAccept.Interrupted, failedAccept(Errno.EINTR.linux))
        assertEquals(FailedAccept.NothingYet, failedAccept(Errno.EAGAIN.linux))
        val tooMany = SocketError.Failed(SocketCall.Accept, SystemCause.TooManyOpenFiles, Errno.EMFILE.linux)
        assertEquals(FailedAccept.GaveUp(tooMany), failedAccept(Errno.EMFILE.linux))
    }

    @Test
    fun `an interrupted poll wait reports no events and any other failure names epoll_wait`() {
        assertEquals(Ok(emptyList()), failedPollWait(Errno.EINTR.linux))
        assertEquals(
            Err(SocketError.Failed(SocketCall.EpollWait, SystemCause.BadDescriptor, Errno.EBADF.linux)),
            failedPollWait(Errno.EBADF.linux),
        )
    }

    @Test
    fun `a call that failed keeps the errno and its cause`() {
        assertEquals(
            SocketError.Failed(SocketCall.EpollCtl, SystemCause.NoSpace, Errno.ENOSPC.linux),
            SocketCall.EpollCtl.failed(Errno.ENOSPC.linux),
        )
        assertEquals(
            SocketError.Failed(SocketCall.Socket, SystemCause.Other, EAFNOSUPPORT),
            SocketCall.Socket.failed(EAFNOSUPPORT),
        )
    }

    @Test
    fun `a thread the system will not start is short of resources and not a call that would block`() {
        assertEquals(
            SocketError.Failed(SocketCall.ThreadCreate, SystemCause.NoResources, Errno.EAGAIN.linux),
            SocketCall.ThreadCreate.failed(Errno.EAGAIN.linux),
        )
    }

    @Test
    fun `only EINTR makes a call again`() {
        assertTrue(interrupted(Errno.EINTR.linux))
        assertFalse(interrupted(Errno.EAGAIN.linux))
    }

    private companion object {
        const val PATH = "/run/kern-socket-test/absent.sock"
        const val EAFNOSUPPORT = 97
        const val EPROTOTYPE = 91
        const val ETOOMANYREFS = 109
    }
}
