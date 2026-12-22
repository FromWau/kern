package com.fromwau.kern.fs

/**
 * How [writeText], [writeBytes] and [copyTo] replace the content of a file that is already there. A new file is
 * written by rename in every mode but [InPlace], also through a symlink whose target is missing.
 *
 * On Windows native a rename replaces the file in one call, which Windows documents as a replacement but not as a
 * single step.
 */
public sealed interface WriteMode {
    /**
     * Renames when the file has no other hard links, belongs to this user, and the new file can be given its
     * group, ACL and extended attributes; writes in place when any of these is not so or cannot be read. The default.
     * A rename the system refuses as busy, as Linux refuses one over a mount point such as a file bind-mounted into a
     * container, is not an error here: the temp is deleted and the content written in place.
     */
    public data object Auto : WriteMode

    /**
     * Always renames, and refuses with [FileError.AtomicRefused] a file it knows a rename would change: one with
     * other hard links, another owner, or a group, ACL or extended attributes the new file cannot be given. What
     * cannot be read refuses nothing, so it renames when the links cannot be read, and where only the owner cannot,
     * as on Node on Windows, other hard links still refuse it. A rename the system refuses as busy, as over a mount
     * point, is [FileError.WriteFailed] with [com.fromwau.kern.host.SystemCause.Busy], the file as it was.
     */
    public data object Atomic : WriteMode

    /**
     * Always renames, whatever that cuts off: other hard links keep the old content, another user's file becomes
     * this user's, and the group, ACL and extended attributes are kept when they can be. When it cannot, the new
     * file gets the old one's permissions without the group's, so a `660` file becomes `600`. A file this process may
     * not read or write, or a folder it may not write, is still refused as by every write. A rename refused as busy is
     * [FileError.WriteFailed] with [com.fromwau.kern.host.SystemCause.Busy], as for [Atomic].
     */
    public data object Replace : WriteMode

    /** Writes into the file itself, with a backup beside it, so its inode, owner and hard links stay. */
    public data object InPlace : WriteMode
}

/** What [copyTo] did: wrote its target, as [Written] says how, or left it [Unchanged]; [info] describes it now. */
public sealed interface Copied {
    /** The file this call left, as [info] would describe it. */
    public val info: FileInfo

    /** Nothing was written: [copyTo] was asked to copy a file onto itself, which [info] describes. */
    public data class Unchanged(override val info: FileInfo) : Copied
}

/**
 * How a write replaced the file's content, the [way], and the file it left: [info] is read once its content and
 * modification time are in and, for a rename, once it is renamed. Linux, Apple and Windows native, the JVM and Android
 * read it from the written file itself, so a file another process puts at the path afterwards is never the one it
 * describes. Without `/proc` the JVM and Android look the path up by name right after the write.
 *
 * ```kotlin
 * val written = notes.writeText(text).getOrElse { return warn(it) }
 * println("saved ${written.info.size} bytes, ${written.way}")
 * ```
 */
public data class Written(
    val way: WriteWay,
    override val info: FileInfo,
) : Copied

/** Which of the two ways a write replaced the file's content. */
public enum class WriteWay {
    /** A new file holding the content was renamed over the path, as [WriteMode] describes. */
    Renamed,

    /**
     * The content went into the file itself: by [WriteMode.InPlace], or by a mode that does not rename this file, as
     * [WriteMode] describes.
     */
    InPlace,
}
