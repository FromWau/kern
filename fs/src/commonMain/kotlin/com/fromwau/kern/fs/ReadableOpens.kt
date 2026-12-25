package com.fromwau.kern.fs

import com.fromwau.kern.host.Errno
import com.fromwau.kern.host.valueHere

/** What one open answered: the descriptor, or the errno it failed with. */
internal sealed interface Opened<out D> {
    data class Fd<D>(val fd: D) : Opened<D>

    data class Failed(val errno: Int) : Opened<Nothing>
}

/** The calls one open of a file makes on a target, over its descriptors [D]; each failure is typed by the target. */
internal interface DescriptorCalls<D> {
    /** Opens the file, without waiting when [nonBlocking]. */
    fun open(nonBlocking: Boolean): Opened<D>

    /** What is at the file the open names, a link followed only when the open follows it; null when unknown. */
    fun typeThere(): FileType?

    /** What the file open as [fd] is, or throws why not. */
    fun typeOf(fd: D): FileType

    /** Clears `O_NONBLOCK` on [fd], answering why it could not, or null; null too where the target cannot clear it. */
    fun unblock(fd: D): Exception?

    /** Closes [fd], ignoring a failure. */
    fun close(fd: D)

    /** [errno] from the open as the failure the target types by its cause. */
    fun failure(errno: Int): Exception
}

/**
 * Opens a file through [calls] and refuses anything there but a regular file with [NotRegularFileFailure], or with
 * [streams] anything but that, a FIFO or a character device. Throws why it could not open.
 *
 * Without [streams] the open does not wait: a FIFO that appeared after the caller looked would otherwise block it until
 * something opened the other end. Waiting is switched back on once the file is known to be regular, which ignores it
 * anyway. With [streams] the open waits, since a FIFO opened without waiting reads as ended until a writer comes.
 */
internal fun <D> openReadable(
    streams: Boolean,
    calls: DescriptorCalls<D>,
): D {
    if (streams) {
        // Looked at first, so a waiting open never reaches a socket or a block device.
        val type = calls.typeThere()
        if (type != null && !type.isReadable(streams)) throw NotRegularFileFailure(type)
    }
    // An open that may not wait answers EWOULDBLOCK for a regular file another open holds a lease on.
    val leased = { opened: Opened<D> ->
        opened is Opened.Failed && opened.errno == Errno.EAGAIN.valueHere() && calls.typeThere() == FileType.Regular
    }
    val fd = when (val opened = waitingOutLeases(leased) { calls.open(nonBlocking = !streams) }) {
        is Opened.Fd -> opened.fd
        is Opened.Failed -> {
            val type = when (opened.errno) {
                // A write-only open that does not wait answers this for a FIFO no one reads, and any open for a device
                // with nothing behind it, such as the terminal of a process that has none.
                Errno.ENXIO.valueHere() -> calls.typeThere() ?: FileType.Other
                // A folder opened for writing, or no file at all where the name ends in a slash.
                Errno.EISDIR.valueHere() -> calls.typeThere()
                else -> null
            }
            if (type != null && !type.isReadable(streams)) throw NotRegularFileFailure(type)
            throw calls.failure(opened.errno)
        }
    }
    val refusal = try {
        val type = calls.typeOf(fd)
        when {
            !type.isReadable(streams) -> NotRegularFileFailure(type)
            streams -> null
            else -> calls.unblock(fd)
        }
    } catch (e: Exception) {
        e
    }
    if (refusal != null) {
        calls.close(fd)
        throw refusal
    }
    return fd
}
