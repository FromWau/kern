package com.fromwau.kern.exec

import com.fromwau.kern.host.Errno
import kotlin.jvm.JvmInline

/** The most one read of a child's output takes. */
internal const val READ_SIZE = 64 * 1024

/** The system calls that read, wait for and signal a started child, each answering its failure with an errno. */
internal interface ChildCalls {
    /** Waits until one of [fds] can be read: 0, with [ready] set at the index of each such fd, or errno. */
    fun poll(fds: IntArray, ready: BooleanArray): Int

    /** Reads up to [size] bytes of [fd] into the start of [buffer]. */
    fun read(fd: Int, buffer: ByteArray, size: Int): CallAnswer

    /** The bytes waiting in the pipe [fd], or -1. */
    fun pending(fd: Int): Int

    /** One `waitid` for [id], of [idType], with [options]; see [WaitNumber]. */
    fun waitid(idType: Int, id: Int, options: Int): Waited

    /** Sends [signal] to [pid], a process group when negative: 0 or errno. */
    fun kill(pid: Int, signal: Int): Int

    /** Closes [fd] unless it is -1. */
    fun close(fd: Int)

    /** Makes a poll of the eventfd [fd] return. */
    fun wake(fd: Int)

    /** Takes back what [wake] wrote to [fd], so a poll of it waits again. */
    fun takeWake(fd: Int)
}

/** What a call that opens a descriptor or reads bytes gave: [value], or a failure with [errno]. */
@JvmInline
internal value class CallAnswer private constructor(private val raw: Int) {
    val failed: Boolean get() = raw < 0

    /** The descriptor opened or the count of bytes read, 0 at the end of the file; -1 where the call failed. */
    val value: Int get() = if (raw < 0) -1 else raw

    val errno: Int get() = if (raw < 0) -raw else 0

    companion object {
        fun of(value: Int) = CallAnswer(value)

        fun failed(errno: Int) = CallAnswer(-errno)
    }
}

/** What a `waitid` gave. */
internal sealed interface Waited {
    /** The child ended, as its siginfo's [code] and [status] say. */
    data class Ended(val code: Int, val status: Int) : Waited {
        /** Its exit status, or 128 plus the signal that ended it. */
        val exitCode: Int
            get() {
                val exited = code == WaitNumber.CLD_EXITED.linux
                return exitCodeOf(status.takeIf { exited }, status.takeUnless { exited })
            }
    }

    data class Failed(val errno: Int) : Waited
}

/** The `waitid` id types, options and siginfo code kern uses, by their numbers on every Linux architecture. */
internal enum class WaitNumber(val linux: Int) {
    P_PID(1),
    P_PIDFD(3),
    WEXITED(4),
    WNOWAIT(0x01000000),
    CLD_EXITED(1),
}

/**
 * Waits for the child [pid] to end, by [pidfd] unless it is -1, and reaps it unless [keep]. Retries a wait a signal
 * interrupted.
 */
internal fun ChildCalls.awaitChild(
    pidfd: Int,
    pid: Int,
    keep: Boolean,
): Waited {
    val options = WaitNumber.WEXITED.linux or if (keep) WaitNumber.WNOWAIT.linux else 0
    var byPidfd = pidfd >= 0
    while (true) {
        val waited = if (byPidfd) {
            waitid(WaitNumber.P_PIDFD.linux, pidfd, options)
        } else {
            waitid(WaitNumber.P_PID.linux, pid, options)
        }
        if (waited !is Waited.Failed) return waited
        val errno = Errno.fromLinuxOrNull(waited.errno)
        when {
            // Linux 5.3 opens pidfds but can wait on one only from 5.4 on.
            byPidfd && errno == Errno.EINVAL -> byPidfd = false
            errno != Errno.EINTR -> return waited
        }
    }
}
