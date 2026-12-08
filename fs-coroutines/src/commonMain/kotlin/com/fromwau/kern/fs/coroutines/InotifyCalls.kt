package com.fromwau.kern.fs.coroutines

/**
 * The inotify system calls, as Kotlin/Native and the JVM's FFM each reach them; [fd] is an instance's inotify
 * descriptor.
 */
internal interface InotifyCalls {
    /** A new non-blocking instance with its wake descriptor, or why the system will not open both. */
    fun open(): OpenedInotify

    /** Watches the file or folder at [path] for the events in [mask]. */
    fun addWatch(
        fd: Int,
        path: String,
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

    fun close(fds: InotifyFds)
}

/**
 * An inotify instance's descriptor, and the eventfd its reader waits on beside it. A descriptor closed while a thread
 * waits on it stays open in the kernel until that wait ends, so the reader is woken rather than left to its slice.
 */
internal data class InotifyFds(val inotify: Int, val wake: Int) : OpenedInotify

/** What [InotifyCalls.open] answers: the [InotifyFds], or [Refused]. */
internal sealed interface OpenedInotify {
    /** The system will not open them, [why] naming the call and its errno. */
    data class Refused(val why: String) : OpenedInotify
}

/** What [InotifyCalls.addWatch] answers. */
internal sealed interface AddedWatch {
    /** Watched as [wd], which is the watch already there when another holds the same file. */
    data class Added(val wd: Int) : AddedWatch

    /** Nothing is there, a file is where a folder on the way belongs, or the links on the way go round. */
    data object Missing : AddedWatch

    /** The user's watch limit is reached, [why] naming the call and its errno. */
    data class LimitReached(val why: String) : AddedWatch

    /** The system will not watch it for another reason, such as permissions, [why] naming the call and its errno. */
    data class Refused(val why: String) : AddedWatch
}

/** Why [call] failed with [errno], with the errno's [name] when it is known. */
internal fun callFailed(
    call: String,
    errno: Int,
    name: String?,
): String = if (name == null) "$call errno $errno" else "$call errno $errno ($name)"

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
    val name: String?,
)

// Room for many events at once; one event is at most its header and a name of NAME_MAX + 1 bytes.
internal const val INOTIFY_BUFFER_BYTES = 64 * 1024

/**
 * The errno values the inotify calls are judged by, by their Linux x86_64 numbers: one table for the native binding
 * and the JVM's FFM one, so the two cannot judge a failure differently.
 */
internal enum class InotifyErrno(val number: Int) {
    ENOENT(2),
    EINTR(4),
    EAGAIN(11),
    ENOTDIR(20),
    ENOSPC(28),
    ELOOP(40),
    ;

    companion object {
        fun fromOrNull(number: Int): InotifyErrno? = entries.firstOrNull { it.number == number }
    }
}

/** What an `inotify_add_watch` answering [wd] with [errno] left means, [why] naming the call and its errno. */
internal fun addedWatch(
    wd: Int,
    errno: Int,
    why: () -> String,
): AddedWatch = when {
    wd >= 0 -> AddedWatch.Added(wd)
    else -> when (InotifyErrno.fromOrNull(errno)) {
        // Each says what the path leads to now, which can change: as for a dangling link, wait on the folder above.
        InotifyErrno.ENOENT, InotifyErrno.ENOTDIR, InotifyErrno.ELOOP -> AddedWatch.Missing
        InotifyErrno.ENOSPC -> AddedWatch.LimitReached(why())
        else -> AddedWatch.Refused(why())
    }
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
    ready >= 0 || errno == InotifyErrno.EINTR.number -> InotifyWait.Quiet
    else -> InotifyWait.Failed
}

/** What a failed `read` of the inotify descriptor with [errno] answers: no events yet, or null when it failed. */
internal fun failedRead(errno: Int): List<InotifyRecord>? = when (InotifyErrno.fromOrNull(errno)) {
    InotifyErrno.EAGAIN, InotifyErrno.EINTR -> emptyList()
    else -> null
}
