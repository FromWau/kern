package com.fromwau.kern.terminal

import com.fromwau.kern.host.Errno
import com.fromwau.kern.host.SystemCause

/** The read error for [errno], the platform's [number] as kern names it; [ReadError.Unknown] with no number. */
internal fun readErrorOf(errno: Errno?, number: Int?): ReadError = when {
    errno == Errno.EISDIR -> ReadError.IsADirectory
    // Closed, or open only for writing: there is no standard input to read.
    errno == Errno.EBADF -> ReadError.Unavailable
    number != null -> ReadError.Refused(errno?.cause ?: SystemCause.Other, number)
    else -> ReadError.Unknown()
}

/** The error of a write to [stream] the system refused for [cause] with [number]; [WriteError.Unknown] with none. */
internal fun writeErrorOf(stream: Stream, cause: SystemCause, number: Int?, closedPipe: Boolean): WriteError = when {
    closedPipe -> WriteError.BrokenPipe(stream)
    number != null -> WriteError.Refused(stream, cause, number)
    else -> WriteError.Unknown(stream)
}
