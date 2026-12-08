package com.fromwau.kern.fs.coroutines

import com.fromwau.kern.fs.FileError
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.io.files.Path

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
     * The operating system says when the file changed, and the file is looked up every [fallback] where it will not:
     * after the system refused to watch or a root such as a drive was missing, and on the JVM on macOS. A watch answers
     * [FileError.WatchRefused] once when it starts to look up. The one to use unless it misses changes. A [fallback]
     * that is not positive makes a watch answer [FileError.NotPositive] and end.
     */
    public data class System(val fallback: Duration = 1.seconds) : Watch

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
    val duration = when (this) {
        is Watch.System -> fallback
        is Watch.Poll -> every
        is TextWatch.Read -> every
    }
    return if (duration.isPositive()) null else FileError.NotPositive(path, duration)
}
