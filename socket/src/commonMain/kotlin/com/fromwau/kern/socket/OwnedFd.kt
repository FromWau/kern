package com.fromwau.kern.socket

import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.map
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.ExperimentalAtomicApi

/**
 * A file descriptor you own and close, as [UnixSocket.takeReceivedFds] hands out one that arrived.
 *
 * ```kotlin
 * val bytes = socket.readExactly(count).getOrElse { return Err(it) }
 * socket.takeReceivedFds(1).forEach { fd -> fd.use { useTheFile(it.number) } }
 * ```
 *
 * Constructing one takes ownership of [number]. Closing it more than once closes it once. One object has one owner:
 * where several parts of a program each keep the file, give each its own [dup], so one closing it leaves the others
 * theirs.
 *
 * @property number the descriptor itself, for the system calls that use it. It means nothing once closed, when the
 *   system may give the same number to another file.
 */
@OptIn(ExperimentalAtomicApi::class)
public class OwnedFd(public val number: Int) : AutoCloseable {
    private val open = AtomicBoolean(true)

    /**
     * A second descriptor open on the same file, yours to close apart from this one, as `dup` makes it.
     *
     * @return the copy, [SocketError.Closed] where this one is closed already, [SocketError.Unsupported] on a JVM
     *   that cannot reach the system's descriptors, or [SocketError.Failed] where the system makes no copy, such as
     *   when the process has as many descriptors open as it may.
     */
    public fun dup(): Result<OwnedFd, SocketError> {
        if (!open.load()) return Err(SocketError.Closed)
        unableToReach?.let { return Err(SocketError.Unsupported(it)) }
        return duplicateDescriptor(number).map(::OwnedFd)
    }

    override fun close() {
        if (open.compareAndSet(expectedValue = true, newValue = false)) closeDescriptor(number)
    }

    override fun toString(): String = "OwnedFd($number)"
}

internal fun closeDescriptor(number: Int) {
    // Without libc there is no descriptor of this module's to close.
    if (unableToReach == null) systemSocketCalls.close(number)
}

/** A new descriptor, closed on exec, open on the same file as [number]. */
internal fun duplicateDescriptor(number: Int): Result<Int, SocketError> {
    val copy = systemSocketCalls.duplicate(number)
    return if (copy < 0) Err(SocketCall.Duplicate.failed(-copy)) else Ok(copy)
}
