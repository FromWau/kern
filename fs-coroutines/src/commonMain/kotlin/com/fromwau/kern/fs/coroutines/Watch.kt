package com.fromwau.kern.fs.coroutines

import com.fromwau.kern.fs.FileError
import com.fromwau.kern.path.Path
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * How [textChanges] notices that a file's text may have changed: any [Watch], or [Read] for a file whose text moves
 * while its metadata stays still.
 */
public sealed interface TextWatch {
    /**
     * Read the file every [every], whatever its metadata says. Use it for procfs and sysfs files, such as
     * `/proc/stat`, `/proc/meminfo` or a hwmon `temp1_input`, whose size, modification time and change time stay as
     * they were while the text moves, so no [Watch] could follow them: a [Watch] there answers
     * [FileError.Unwatchable]. For an ordinary file use a [Watch], which reads only when the file changed. An [every]
     * that is not positive makes [textChanges] answer [FileError.NotPositive] and end.
     */
    public data class Read(val every: Duration) : TextWatch
}

/** How [changes] and [textChanges] notice that a file changed: by its [info][com.fromwau.kern.fs.info]. */
public sealed interface Watch : TextWatch {
    /**
     * The operating system says when the file changed. The one to use unless it misses changes.
     *
     * Where it will not watch, as past Linux's limit on inotify watches, on a drive that is not there, or on the JVM
     * on macOS, whose `WatchService` only polls, a watch answers [FileError.WatchRefused] and asks the system again
     * [retryAfter] later, then twice as long after each refusal, up to [retryAtMost]. Once a watch is granted the
     * file's state is answered again and watching goes on; a watch that then wakes for anything but a refusal starts
     * the wait over at [retryAfter]. The same refusal again is no answer, another one is. Nothing looks at the file
     * between two tries, so a change made while it is refused is told once a watch is granted. A [retryAfter] or
     * [retryAtMost] that is not positive makes a watch answer [FileError.NotPositive] and end.
     */
    public data class System(
        val retryAfter: Duration = 1.seconds,
        val retryAtMost: Duration = 30.seconds,
    ) : Watch

    /**
     * The file is looked up every [every], never asking the operating system to watch. Use it where that watch misses
     * changes: on NFS and SMB, inotify does not report a change made on another machine, and on a FUSE mount, a change
     * the file system makes behind the mount. A change undone before the next lookup gives no answer. An [every] that
     * is not positive makes a watch answer [FileError.NotPositive] and end.
     */
    public data class Poll(val every: Duration = 1.seconds) : Watch
}

/** [FileError.NotPositive] for [path] when the duration this watch was given is not positive, else null. */
internal fun TextWatch.notPositiveFor(path: Path): FileError.NotPositive? {
    val durations = when (this) {
        is Watch.System -> listOf(retryAfter, retryAtMost)
        is Watch.Poll -> listOf(every)
        is TextWatch.Read -> listOf(every)
    }
    return durations.firstOrNull { !it.isPositive() }?.let { FileError.NotPositive(path, it) }
}
