package com.fromwau.kern.socket

import com.fromwau.kern.fs.FileType
import com.fromwau.kern.host.Errno
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.test.support.linuxNumber
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What both socket bindings answer for the errno a failed call left. */
class SocketErrnoTest {
    @Test
    fun `a connect waits out a full backlog and gives up refused or missing or denied`() {
        assertEquals(FailedConnect.BacklogFull, failedConnect(Errno.EAGAIN.linuxNumber, PATH))
        assertEquals(
            FailedConnect.GaveUp(SocketError.Refused(PATH)),
            failedConnect(Errno.ECONNREFUSED.linuxNumber, PATH),
        )
        assertEquals(FailedConnect.GaveUp(SocketError.NotFound(PATH)), failedConnect(Errno.ENOENT.linuxNumber, PATH))
        assertEquals(FailedConnect.GaveUp(SocketError.NotFound(PATH)), failedConnect(Errno.ENOTDIR.linuxNumber, PATH))
        assertEquals(FailedConnect.GaveUp(SocketError.Denied(PATH)), failedConnect(Errno.EACCES.linuxNumber, PATH))
        assertEquals(FailedConnect.GaveUp(SocketError.Denied(PATH)), failedConnect(Errno.EPERM.linuxNumber, PATH))
    }

    @Test
    fun `any other connect failure names connect its cause and its errno`() {
        assertEquals(
            FailedConnect.GaveUp(SocketError.Failed(SocketCall.Connect, SystemCause.Loop, Errno.ELOOP.linuxNumber)),
            failedConnect(Errno.ELOOP.linuxNumber, PATH),
        )
        assertEquals(
            FailedConnect.GaveUp(SocketError.Failed(SocketCall.Connect, SystemCause.Other, EPROTOTYPE)),
            failedConnect(EPROTOTYPE, PATH),
        )
    }

    @Test
    fun `a bind in a missing folder is NotFound and in a folder this user may not write is Denied`() {
        assertEquals(ListenError.NotFound(PATH), failedBind(Errno.ENOENT.linuxNumber, PATH))
        assertEquals(ListenError.NotFound(PATH), failedBind(Errno.ENOTDIR.linuxNumber, PATH))
        assertEquals(ListenError.Denied(PATH), failedBind(Errno.EACCES.linuxNumber, PATH))
        assertEquals(ListenError.PathTooLong(PATH), failedBind(Errno.ENAMETOOLONG.linuxNumber, PATH))
    }

    @Test
    fun `a bind where something is in the way is AlreadyExists and Other once that is gone`() {
        assertEquals(ListenError.AlreadyExists(PATH, FileType.Other), failedBind(Errno.EADDRINUSE.linuxNumber, PATH))
    }

    @Test
    fun `any other bind failure names bind its cause and its errno`() {
        assertEquals(
            ListenError.Failed(SocketCall.Bind, SystemCause.ReadOnly, Errno.EROFS.linuxNumber),
            failedBind(Errno.EROFS.linuxNumber, PATH),
        )
    }

    @Test
    fun `a receive with nothing yet is NothingYet a reset is HungUp and any other failure names recvmsg`() {
        assertEquals(Received.NothingYet, failedReceive(Errno.EAGAIN.linuxNumber))
        assertEquals(Received.HungUp, failedReceive(Errno.ECONNRESET.linuxNumber))
        assertEquals(
            Received.Failed(SocketError.Failed(SocketCall.Receive, SystemCause.BadDescriptor, Errno.EBADF.linuxNumber)),
            failedReceive(Errno.EBADF.linuxNumber),
        )
        assertEquals(
            Received.Failed(SocketError.Failed(SocketCall.Receive, SystemCause.NoResources, Errno.ENOMEM.linuxNumber)),
            failedReceive(Errno.ENOMEM.linuxNumber),
        )
    }

    @Test
    fun `a send with no room yet is NothingYet and a gone peer is Closed`() {
        assertEquals(Sent.NothingYet, failedSend(Errno.EAGAIN.linuxNumber))
        assertEquals(Sent.Failed(SocketError.Closed), failedSend(Errno.EPIPE.linuxNumber))
        assertEquals(Sent.Failed(SocketError.Closed), failedSend(Errno.ECONNRESET.linuxNumber))
    }

    @Test
    fun `any other send failure names sendmsg its cause and its errno`() {
        assertEquals(
            Sent.Failed(SocketError.Failed(SocketCall.Send, SystemCause.BadDescriptor, Errno.EBADF.linuxNumber)),
            failedSend(Errno.EBADF.linuxNumber),
        )
        assertEquals(
            Sent.Failed(SocketError.Failed(SocketCall.Send, SystemCause.Other, ETOOMANYREFS)),
            failedSend(ETOOMANYREFS),
        )
    }

    @Test
    fun `an accept is tried again when interrupted and waits when no client is there`() {
        assertEquals(FailedAccept.Interrupted, failedAccept(Errno.EINTR.linuxNumber))
        assertEquals(FailedAccept.NothingYet, failedAccept(Errno.EAGAIN.linuxNumber))
        val tooMany = SocketError.Failed(SocketCall.Accept, SystemCause.TooManyOpenFiles, Errno.EMFILE.linuxNumber)
        assertEquals(FailedAccept.GaveUp(tooMany), failedAccept(Errno.EMFILE.linuxNumber))
    }

    @Test
    fun `an interrupted poll wait reports no events and any other failure names epoll_wait`() {
        assertEquals(Ok(emptyList()), failedPollWait(Errno.EINTR.linuxNumber))
        assertEquals(
            Err(SocketError.Failed(SocketCall.EpollWait, SystemCause.BadDescriptor, Errno.EBADF.linuxNumber)),
            failedPollWait(Errno.EBADF.linuxNumber),
        )
    }

    @Test
    fun `a call that failed keeps the errno and its cause`() {
        assertEquals(
            SocketError.Failed(SocketCall.EpollCtl, SystemCause.NoSpace, Errno.ENOSPC.linuxNumber),
            SocketCall.EpollCtl.failed(Errno.ENOSPC.linuxNumber),
        )
        assertEquals(
            SocketError.Failed(SocketCall.Socket, SystemCause.Other, EAFNOSUPPORT),
            SocketCall.Socket.failed(EAFNOSUPPORT),
        )
    }

    @Test
    fun `a thread the system will not start is short of resources and not a call that would block`() {
        assertEquals(
            SocketError.Failed(SocketCall.ThreadCreate, SystemCause.NoResources, Errno.EAGAIN.linuxNumber),
            SocketCall.ThreadCreate.failed(Errno.EAGAIN.linuxNumber),
        )
    }

    @Test
    fun `only EINTR makes a call again`() {
        assertTrue(interrupted(Errno.EINTR.linuxNumber))
        assertFalse(interrupted(Errno.EAGAIN.linuxNumber))
    }

    private companion object {
        val PATH = Path("/run/kern-socket-test/absent.sock")
        const val EAFNOSUPPORT = 97
        const val EPROTOTYPE = 91
        const val ETOOMANYREFS = 109
    }
}
