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

    /** Nothing is there, or a file is where a folder on the way belongs. */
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
