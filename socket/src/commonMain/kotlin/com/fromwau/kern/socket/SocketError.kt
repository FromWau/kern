package com.fromwau.kern.socket

import com.fromwau.kern.fs.FileType
import com.fromwau.kern.host.NativeUnavailable
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.printed
import com.fromwau.kern.result.ResultError

/** Why a socket could not be reached or used, or stopped being usable. */
public sealed interface SocketError : ResultError {
    /**
     * Nothing is at [path], or a folder on the way is missing or is a file, so nothing listens there.
     *
     * @property path the path as given.
     */
    public data class NotFound(val path: Path) : SocketError {
        override fun toString(): String = printed("NotFound", "path" to path)
    }

    /**
     * [path] names no socket any system call could reach, as [problem] says; nothing was asked of the system.
     *
     * @property path the path as given.
     * @property problem what is wrong with it.
     */
    public data class InvalidPath(val path: Path, val problem: PathProblem) : SocketError {
        override fun toString(): String = printed("InvalidPath", "path" to path, "problem" to problem)
    }

    /** The other end hung up or reset the connection, or this end was closed, before the read or write was done. */
    public data object Closed : SocketError

    /**
     * Descriptors the peer sent with the bytes this read reached were closed by the system before this process got
     * them, as happens when it holds as many descriptors as its limit, `RLIMIT_NOFILE`, lets it.
     *
     * The bytes that came with them are kept, and the next read returns them. The descriptors that did arrive are in
     * [UnixSocket.takeReceivedFds].
     */
    public data object DescriptorsDropped : SocketError

    /**
     * A socket file is at [path], but nothing accepts on it, as is left behind when its server dies.
     *
     * @property path the path as given.
     */
    public data class Refused(val path: Path) : SocketError {
        override fun toString(): String = printed("Refused", "path" to path)
    }

    /**
     * This user may not connect to the socket at [path]: it lacks write permission on the socket file, or search
     * permission on a folder on the way, or a security policy forbids it.
     *
     * @property path the path as given.
     */
    public data class Denied(val path: Path) : SocketError {
        override fun toString(): String = printed("Denied", "path" to path)
    }

    /**
     * [path] is too long for a socket address, which holds 107 bytes; nothing was asked of the system.
     *
     * @property path the path as given.
     */
    public data class PathTooLong(val path: Path) : SocketError {
        override fun toString(): String = printed("PathTooLong", "path" to path)
    }

    /** A read was asked for while another read of the same socket was still running; the running one goes on. */
    public data object ReadInProgress : SocketError

    /**
     * A read was asked for a number of bytes below 0.
     *
     * @property count the number asked for.
     */
    public data class NegativeCount(val count: Int) : SocketError

    /** Descriptors were given to write with no bytes to carry them; nothing was sent. */
    public data object FdsWithoutBytes : SocketError

    /**
     * More descriptors were given to one write than Linux sends with one message, 253; nothing was sent.
     *
     * @property count how many were given.
     */
    public data class TooManyFds(val count: Int) : SocketError

    /**
     * This JVM cannot reach the system's sockets: it runs on a system other than x86_64 or aarch64 Linux, or it
     * denies native access.
     *
     * @property why which of those it is, and so what would fix it.
     */
    public data class Unsupported(val why: NativeUnavailable) : SocketError

    /**
     * The system call [call] failed for a reason none of the other cases names.
     *
     * The causes a caller can meet: [SystemCause.TooManyOpenFiles] where the process or the system holds as many
     * descriptors as it may (`socket`, `socketpair`, `accept4`, `fcntl`, `epoll_create1`, `eventfd`);
     * [SystemCause.NoResources] where the system is short of memory or buffers, or starts no more threads
     * (`pthread_create`); [SystemCause.NoSpace] where this user watches as many descriptors as
     * `/proc/sys/fs/epoll/max_user_watches` allows (`epoll_ctl`); [SystemCause.Loop] for too many symlinks on the way
     * to a connect's path; [SystemCause.Denied] where a security policy forbids a new socket or an accept;
     * [SystemCause.BadDescriptor] where a descriptor given to a write was closed before it was sent;
     * [SystemCause.NoResources] where a read (`recvmsg`) finds the system short of memory. Anything else is
     * [SystemCause.Other], [errno] saying which, as `ETOOMANYREFS` where the descriptors sent and not yet received
     * pass the process's open file limit.
     *
     * @property call the C call that failed.
     * @property cause what the failure means, read from [errno].
     * @property errno the error number the call gave, as Linux numbers it; null where the system gave none, as when a
     *   JVM starts no more threads.
     */
    public data class Failed(val call: SocketCall, val cause: SystemCause, val errno: Int?) : SocketError
}

/** Why [UnixSocketServer.listen] could not listen. */
public sealed interface ListenError : ResultError {
    /**
     * A server answers at [path].
     *
     * @property path the path as given.
     */
    public data class InUse(val path: Path) : ListenError {
        override fun toString(): String = printed("InUse", "path" to path)
    }

    /**
     * Something a server may not replace is at [path]: a file, folder or link, or a socket file that could not be
     * told dead or be removed. A server that started at [path] since the listen looked is a [FileType.Socket] here.
     *
     * @property path the path as given.
     * @property type what is there, read without following a link, so any link is [FileType.Symlink]; it is
     *   [FileType.Other] when it could no longer be looked up.
     */
    public data class AlreadyExists(val path: Path, val type: FileType) : ListenError {
        override fun toString(): String = printed("AlreadyExists", "path" to path, "type" to type)
    }

    /**
     * The folder [path] goes in is missing, or a folder on the way is a file.
     *
     * @property path the path as given.
     */
    public data class NotFound(val path: Path) : ListenError {
        override fun toString(): String = printed("NotFound", "path" to path)
    }

    /**
     * [path] names no file a socket could be made at, as [SocketError.InvalidPath] says.
     *
     * @property path the path as given.
     * @property problem what is wrong with it.
     */
    public data class InvalidPath(val path: Path, val problem: PathProblem) : ListenError {
        override fun toString(): String = printed("InvalidPath", "path" to path, "problem" to problem)
    }

    /**
     * This user may not make a socket file at [path]: it lacks write permission on the folder, or search permission
     * on a folder on the way.
     *
     * @property path the path as given.
     */
    public data class Denied(val path: Path) : ListenError {
        override fun toString(): String = printed("Denied", "path" to path)
    }

    /**
     * [path] is too long for a socket address, as [SocketError.PathTooLong] says.
     *
     * @property path the path as given.
     */
    public data class PathTooLong(val path: Path) : ListenError {
        override fun toString(): String = printed("PathTooLong", "path" to path)
    }

    /**
     * This JVM cannot reach the system's sockets, as [SocketError.Unsupported] says.
     *
     * @property why which reason it is.
     */
    public data class Unsupported(val why: NativeUnavailable) : ListenError

    /**
     * The system call [call] failed for a reason none of the other cases names, as [SocketError.Failed] says; a
     * `bind` adds [SystemCause.ReadOnly] for a folder on a read-only file system, and [SystemCause.Loop] for too many
     * symlinks on the way.
     *
     * @property call the C call that failed.
     * @property cause what the failure means, read from [errno].
     * @property errno the error number the call gave, as Linux numbers it; null where the system gave none.
     */
    public data class Failed(val call: SocketCall, val cause: SystemCause, val errno: Int?) : ListenError
}

/** Why a path names no socket, which a listen or connect checks before any system call. */
public enum class PathProblem {
    /** The path is empty, which names no file; the system would take it for a hidden abstract socket instead. */
    Empty,

    /** The path holds a NUL, where the system would end it, so it would reach another file. */
    Nul,
}

/** A C call a socket makes, by its name in [cName]. */
public enum class SocketCall(public val cName: String) {
    Socket("socket"),
    SocketPair("socketpair"),
    Connect("connect"),
    Bind("bind"),
    Listen("listen"),
    Accept("accept4"),
    Send("sendmsg"),
    Receive("recvmsg"),
    Shutdown("shutdown"),

    /** The copy [OwnedFd.dup] makes. */
    Duplicate("fcntl"),
    EpollCreate("epoll_create1"),
    EpollCtl("epoll_ctl"),
    EpollWait("epoll_wait"),
    EventFd("eventfd"),

    /** The thread every socket waits on, which a JVM starts with its own call. */
    ThreadCreate("pthread_create"),
}
