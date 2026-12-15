package com.fromwau.kern.fs.coroutines

import com.fromwau.kern.host.Errno
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.fromSystemBytes

/**
 * The inotify system calls, as Kotlin/Native and the JVM's FFM each reach them; [fd] is an instance's inotify
 * descriptor. [inotifyInit] and [eventfd] answer as the system call does, but with minus the errno where it failed.
 */
internal interface InotifyCalls {
    /** A new non-blocking inotify instance's descriptor, closed on exec. */
    fun inotifyInit(): Int

    /** A new non-blocking eventfd's descriptor, closed on exec. */
    fun eventfd(): Int

    /** Watches the file or folder at [path] for the events in [mask]. */
    fun addWatch(
        fd: Int,
        path: Path,
        mask: Int,
    ): AddedWatch

    fun removeWatch(
        fd: Int,
        wd: Int,
    )

    /** Waits at most [millis] for events to read; [InotifyWait.Quiet] too once [wake] was called. */
    fun await(
        fds: InotifyFds,
        millis: Int,
    ): InotifyWait

    /** Ends the wait [await] is in now on [fds], and every later one at once. */
    fun wake(fds: InotifyFds)

    /** The events ready to read, none when there are none yet, or null when the read failed. */
    fun read(fd: Int): List<InotifyRecord>?

    fun close(fd: Int)
}

/** A new inotify instance with its wake descriptor, or why the system will not open both; never one of them alone. */
internal fun InotifyCalls.openInotify(): OpenedInotify {
    val inotify = inotifyInit()
    if (inotify < 0) return inotifyRefusal(-inotify)
    val wake = eventfd()
    if (wake < 0) {
        close(inotify)
        return inotifyRefusal(-wake)
    }
    return InotifyFds(inotify, wake)
}

/** Closes the inotify instance, then its wake. */
internal fun InotifyCalls.close(fds: InotifyFds) {
    close(fds.inotify)
    close(fds.wake)
}

/**
 * An inotify instance's descriptor, and the eventfd its reader waits on beside it. A descriptor closed while a thread
 * waits on it stays open in the kernel until that wait ends, so the reader is woken rather than left to its slice.
 */
internal data class InotifyFds(val inotify: Int, val wake: Int) : OpenedInotify

/** What [openInotify] answers: the [InotifyFds], or the [WatchRefusal] of the call that failed. */
internal sealed interface OpenedInotify

/** What [InotifyCalls.addWatch] answers: these, or the [WatchRefusal] of the call. */
internal sealed interface AddedWatch {
    /** Watched as [wd], which is the watch already there when another holds the same file. */
    data class Added(val wd: Int) : AddedWatch

    /** Nothing is there, a file is where a folder on the way belongs, or the links on the way go round. */
    data object Missing : AddedWatch
}

/**
 * The refusal of an inotify call that failed with [errno], a Linux number. `inotify_add_watch` sets `ENOSPC` when the
 * user's limit on watches is reached, which is [SystemCause.NoResources] here, not a full disk, as Rust's `notify`
 * reads it too.
 */
internal fun inotifyRefusal(errno: Int): WatchRefusal {
    val cause = if (errno == Errno.ENOSPC.linux) SystemCause.NoResources else SystemCause.ofErrno(errno)
    return WatchRefusal(cause, errno)
}

/**
 * Whether [error] says nothing is at a path now: nothing is there, a file is where a folder on the way belongs, or the
 * links on the way go round. Each says what the path leads to now, which can change, so as for a dangling link the
 * watcher waits on the folder above.
 */
internal fun leavesPathMissing(error: Errno?): Boolean = when (error) {
    Errno.ENOENT, Errno.ENOTDIR, Errno.ELOOP -> true
    else -> false
}

/** What one [InotifyCalls.await] ends with. */
internal enum class InotifyWait {
    Ready,
    Quiet,
    Failed,
}

/** One inotify event: its watch, its event bits, and the entry name an event inside a folder carries. */
internal data class InotifyRecord(
    val wd: Int,
    val mask: Int,
    val name: OsString?,
)

// Room for many events at once; one event is at most its header and a name of NAME_MAX + 1 bytes.
internal const val INOTIFY_BUFFER_BYTES = 64 * 1024

// struct inotify_event's wd, mask, cookie and len, each 32 bits, before the name.
private const val EVENT_HEADER_BYTES = 16

/**
 * The events a `read` of an inotify descriptor left in [buffer] up to [length]: each a header of wd, mask, cookie and
 * name length, then a name of that many bytes padded with NULs. Little-endian, as every CPU inotify is reached on here.
 */
internal fun inotifyRecords(
    buffer: ByteArray,
    length: Int,
): List<InotifyRecord> {
    val records = mutableListOf<InotifyRecord>()
    var offset = 0
    while (offset < length) {
        val nameStart = offset + EVENT_HEADER_BYTES
        val nameEnd = nameStart + buffer.littleEndianIntAt(offset + 12)
        val name = if (nameEnd == nameStart) {
            null
        } else {
            OsString.fromSystemBytes(buffer.copyOfRange(nameStart, buffer.firstNul(nameStart, nameEnd)))
        }
        records += InotifyRecord(buffer.littleEndianIntAt(offset), buffer.littleEndianIntAt(offset + 4), name)
        offset = nameEnd
    }
    return records
}

private fun ByteArray.littleEndianIntAt(index: Int): Int = (0 until Int.SIZE_BYTES).fold(0) { value, byte ->
    value or ((this[index + byte].toInt() and 0xFF) shl (byte * Byte.SIZE_BITS))
}

/** Where the first NUL from [start] is, or [end] where none comes before it. */
private fun ByteArray.firstNul(
    start: Int,
    end: Int,
): Int = (start until end).firstOrNull { this[it] == 0.toByte() } ?: end

/** What an `inotify_add_watch` answering [wd] with [errno] left means. */
internal fun addedWatch(
    wd: Int,
    errno: Int,
): AddedWatch = when {
    wd >= 0 -> AddedWatch.Added(wd)
    leavesPathMissing(Errno.fromLinuxOrNull(errno)) -> AddedWatch.Missing
    else -> inotifyRefusal(errno)
}

/**
 * What a `poll` on the inotify descriptor and the wake descriptor answering [ready] with [errno] left means,
 * [wakeRevents] being the wake descriptor's revents.
 */
internal fun inotifyWait(
    ready: Int,
    wakeRevents: Int,
    errno: Int,
): InotifyWait = when {
    ready > 0 && wakeRevents == 0 -> InotifyWait.Ready
    ready >= 0 || errno == Errno.EINTR.linux -> InotifyWait.Quiet
    else -> InotifyWait.Failed
}

/** What a failed `read` of the inotify descriptor with [errno] answers: no events yet, or null when it failed. */
internal fun failedRead(errno: Int): List<InotifyRecord>? = when (Errno.fromLinuxOrNull(errno)) {
    Errno.EAGAIN, Errno.EINTR -> emptyList()
    else -> null
}
