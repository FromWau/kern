package com.fromwau.kern.fs

import com.fromwau.kern.host.Errno
import com.fromwau.kern.host.NativeUnavailable
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.host.valueHere
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.cutToPrint
import com.fromwau.kern.path.printed
import com.fromwau.kern.path.toEscapedString
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.ResultError
import com.fromwau.kern.text.InternalKernApi
import kotlinx.io.IOException
import kotlin.time.Duration

/** Why a file operation failed. Every case names the [path] it is about. */
public sealed interface FileError : ResultError {
    public val path: Path

    /** What reading a whole file, with [readBytes] or [readText], can fail with. */
    public sealed interface ReadFileError : FileError

    /** What writing a whole file, with [writeBytes] or [writeText], can fail with. */
    public sealed interface WriteFileError : FileError

    /** What looking a path up, as [info] and [realPath] do, can fail with; so can every whole-file read and write. */
    public sealed interface LookupError : ReadFileError, WriteFileError

    /**
     * Nothing is at [path]: it is missing, a symlink whose target is missing, or a path that runs through a file
     * and so cannot resolve. A path that could not be looked up is [Inaccessible] instead, on every target.
     */
    public data class NotFound(override val path: Path) : LookupError {
        override fun toString(): String = printed("NotFound", "path" to path)
    }

    /**
     * Something is already at [path], a symlink whose target is missing included, where [createSymlink] or
     * [createDirectoryAtomically] would make something new and never replaces what is there, or something that is no
     * link or folder is where [switchSymlinkTo] would replace a link. [type] is what is there,
     * read without following a link as [fileType] with `followLinks = false` reads it, so any link is
     * [FileType.Symlink]; it is [FileType.Other] when it could no longer be looked up.
     */
    public data class AlreadyExists(
        override val path: Path,
        val type: FileType,
    ) : FileError {
        override fun toString(): String = printed("AlreadyExists", "path" to path, "type" to type)
    }

    /**
     * [path] could not be read or looked up, for the [cause] the platform gave in [exception], when it gave one. Two
     * are equal when [path] and [cause] are, whatever their [exception].
     */
    public data class Inaccessible(
        override val path: Path,
        val cause: SystemCause,
        val exception: Throwable?,
    ) : LookupError {
        override fun toString(): String = printed(
            "Inaccessible",
            "path" to path,
            "cause" to cause,
            "exception" to exception.shownBeside(path),
        )

        override fun equals(other: Any?): Boolean = other is Inaccessible && path == other.path && cause == other.cause

        override fun hashCode(): Int = hashOf(path, cause)
    }

    /**
     * kern cannot make this call from this runtime, for the reason [why] gives; [path] is the one this call was
     * given. The JVM answers it where it cannot call the system's C library, and a browser for every call. WASI answers
     * it for a call that takes a lock or a claim, and for every call when the host pre-opened no folder. Node.js
     * answers it for a call that takes a lock or a claim where it has no `node:ffi`, refuses it, runs on a CPU other
     * than x64 or arm64, or runs on a Windows host. Native targets and Android always can.
     */
    public data class Unsupported(
        override val path: Path,
        val why: NativeUnavailable,
    ) : LookupError {
        override fun toString(): String = printed("Unsupported", "path" to path, "why" to why)
    }

    /** The folder [path] holds a name this runtime cannot list, so none of its entries can be, as on wasmtime. */
    public data class UnlistableName(
        override val path: Path,
    ) : LookupError {
        override fun toString(): String = printed("UnlistableName", "path" to path)
    }

    /**
     * A directory, FIFO, device or socket stands where a regular file was expected, or a symlink, where the call never
     * writes through one, as [mirrorTo] and [Writer] calls do.
     */
    public data class NotRegularFile(
        override val path: Path,
        val type: FileType,
    ) : ReadFileError, WriteFileError {
        override fun toString(): String = printed("NotRegularFile", "path" to path, "type" to type)
    }

    /** [readSymlink] found no symlink at [path] but a [type]. */
    public data class NotASymlink(
        override val path: Path,
        val type: FileType,
    ) : FileError {
        override fun toString(): String = printed("NotASymlink", "path" to path, "type" to type)
    }

    /**
     * A file, FIFO, device, socket or symlink stands where a directory was expected. [type] is what is there
     * instead, [FileType.Symlink] for a link a folder cannot replace.
     */
    public data class NotADirectory(
        override val path: Path,
        val type: FileType,
    ) : WriteFileError {
        override fun toString(): String = printed("NotADirectory", "path" to path, "type" to type)
    }

    /**
     * [path] holds at least [atLeastBytes] bytes, more than the caller's limit of [limitBytes]. It is a lower
     * bound: a read that crosses the limit stops there instead of measuring the rest.
     */
    public data class TooLarge(
        override val path: Path,
        val limitBytes: Long,
        val atLeastBytes: Long,
    ) : ReadFileError {
        override fun toString(): String = printed(
            "TooLarge",
            "path" to path,
            "limitBytes" to limitBytes,
            "atLeastBytes" to atLeastBytes,
        )
    }

    /**
     * A check refused what is at [path], which [info] describes, for the reason [why] gives: the `accept` check given
     * to [readText] or [readBytes], as the file was once opened, or the check a `trusted` read makes of that file and
     * its folder, and nothing was read; the check [singleInstance] makes of its `state` folder, which someone else owns
     * or the group or others may write, and nothing was locked or written; or the check a [Writer] makes of its root, a
     * file it reads or a folder on the way, and nothing was done. [asked] is the path the call was given, which [path]
     * differs from when the refused place is a folder on the way to it, or a file read by its real path, as through a
     * link at the path or on the way. Printed, it shows [path], [asked] when it differs, [why] and the permissions
     * [info] holds, as `Refused(/srv/app: OthersMayWrite, rwxrwxrwx)` or
     * `Refused(/srv/app for /srv/app/config: OtherOwner)`.
     */
    public data class Refused(
        override val path: Path,
        val info: FileInfo,
        val why: RefusedBecause,
        val asked: Path,
    ) : ReadFileError {
        override fun toString(): String {
            val shown = path.toEscapedString()
            val place = if (asked == path) shown else "$shown for ${asked.toEscapedString()}"
            return "Refused($place: $why${info.permissions?.let { ", $it" } ?: ""})"
        }
    }

    /**
     * A [WriteMode.Atomic] write refused to replace [path], since a rename would change it in the way [why] says.
     * Nothing was written.
     */
    public data class AtomicRefused(
        override val path: Path,
        val why: AtomicRefusal,
    ) : WriteFileError {
        override fun toString(): String = printed("AtomicRefused", "path" to path, "why" to why)
    }

    /**
     * The name or link target a call was given is not one this call makes, as the case says: [InvalidRelativePath],
     * [Escapes], [InvalidName] or [NameTooLong]. Nothing was changed.
     */
    public sealed interface NameRefused : FileError

    /**
     * A name of [bytes] in UTF-8, longer than the 255 a name may take, or than a file system that takes fewer refused:
     * one in [path] itself, or one a write of [path], [createDirectoryAtomically] or [switchSymlinkTo] would make
     * beside it, as [name] says. Nothing was created.
     * Printed, each name in [path] over 64 characters is cut there and followed by its length in bytes.
     */
    public data class NameTooLong(
        override val path: Path,
        val name: LongName,
        val bytes: Int,
    ) : NameRefused, LookupError {
        override fun toString(): String = "NameTooLong(path=${path.namesCutToPrint()}, name=$name, bytes=$bytes)"
    }

    /**
     * [path] holds what no name may, as [reason] says, or the name [singleInstance] was given is not one name; or, as
     * [NameProblem.LinksToItself], [Writer.switchSymlink] was asked to point the link [path] at itself. Nothing was
     * looked up or created. Printed, a NUL in [path] shows as `\0`, and [path] itself keeps it.
     */
    public data class InvalidName(
        override val path: Path,
        val reason: NameProblem,
    ) : NameRefused, LookupError {
        override fun toString(): String =
            "InvalidName(path=${path.toEscapedString().replace("${Char(0)}", "\\0")}, reason=$reason)"
    }

    /**
     * A [Writer] was asked to act on [path], which it may not reach: a symlink on the way there leads out of
     * [boundary], the folder the writer keeps to, or steps out of it on its way back in; or [path] lies outside the
     * writer's root, as a leftover handed to [Writer.discard] can; or the target [Writer.switchSymlink] was given for
     * the link [path] leads out of [boundary] by its names. [boundary] is the writer's own root, for a child writer
     * the boundary of the writer it was made from, and for a stage the folder it builds, named as it will be placed.
     * [resolved] is where it leads:
     * - for a link on the way, the real path of the folder it names;
     * - for a link at [path] itself, or the last link of a chain there, or a switched link's target, that target
     *   joined to the link's folder and read by name, `/etc` for `current -> /etc`;
     * - for a path outside the root, its own folder.
     *
     * Nothing was read, written, created, moved, removed or locked.
     */
    public data class Escapes(
        override val path: Path,
        val boundary: Path,
        val resolved: Path,
    ) : NameRefused {
        override fun toString(): String = printed(
            "Escapes",
            "path" to path,
            "boundary" to boundary,
            "resolved" to resolved,
        )
    }

    /**
     * Writing, deleting or moving the file, or creating a directory, failed, for the [cause] the platform gave in
     * [exception], if any. [at] is the spot the system refused when it is not [path] itself, and null otherwise, as
     * when writing the content failed: a temp or stage, a backup, the file a link at [path] leads to, a folder on the
     * way, or a claim, as [FailedAt] lists them. Two are equal when every field but [exception] is.
     */
    public data class WriteFailed(
        override val path: Path,
        val cause: SystemCause,
        val exception: Throwable?,
        val at: FailedAt? = null,
    ) : WriteFileError {
        override fun toString(): String = printed(
            "WriteFailed",
            "path" to path,
            "cause" to cause,
            "exception" to exception.shownBeside(path, at?.path),
            "at" to at,
        )

        override fun equals(other: Any?): Boolean =
            other is WriteFailed && path == other.path && cause == other.cause && at == other.at

        override fun hashCode(): Int = hashOf(path, cause, at)
    }

    /**
     * An [AppendFile.append] put the first [written] bytes it was given at the end of the file at [path], and the
     * system then refused the rest for [cause], as a disk that fills up or a file size limit refuses them. [errno] is
     * the C library's error number where the platform gives one: on Linux, Apple and Android, and on the JVM where
     * kern calls the C library itself; it is null otherwise, and for [SystemCause.WriteZero], a write that took none
     * of the bytes left without an error.
     *
     * An append that wrote none of its bytes is [WriteFailed] instead. To write the rest, append the bytes from
     * [written] on: none of them is in the file.
     */
    public data class PartlyWritten(
        override val path: Path,
        val written: Long,
        val cause: SystemCause,
        val errno: Int?,
    ) : FileError {
        override fun toString(): String = printed(
            "PartlyWritten",
            "path" to path,
            "written" to written,
            "cause" to cause,
            "errno" to errno,
        )
    }

    /**
     * A write in place, by [writeText], [writeBytes], [writeStreamed] or [copyTo], failed or was abandoned after
     * emptying [path], and undoing it failed too, so [path] is damaged; or [Writer.restore] failed after emptying it.
     * On Windows native, also a move onto a symlink or junction to a folder at [path], which Windows replaces only by
     * removing it first: the move failed, and the link could not be put back, so nothing is at [path] any more.
     *
     * [backup] is the copy holding the old content, or null when there is none to put back: the file was new,
     * or the copy is no longer there. [cause] and [exception] are why putting the old content back failed, which is
     * what left the file damaged; a failed write's own failure is the condition this is a consequence of. [at] is the
     * spot the system refused when it is not [path] itself, such as [FailedAt.Backup] for the backup it was putting
     * back, and null otherwise. Two are equal when every field but [exception] is.
     */
    public data class RestoreFailed(
        override val path: Path,
        val cause: SystemCause,
        val exception: Throwable?,
        val backup: Path?,
        val at: FailedAt? = null,
    ) : WriteFileError {
        override fun toString(): String = printed(
            "RestoreFailed",
            "path" to path,
            "cause" to cause,
            "exception" to exception.shownBeside(path, backup, at?.path),
            "backup" to backup,
            "at" to at,
        )

        override fun equals(other: Any?): Boolean =
            other is RestoreFailed &&
                path == other.path &&
                cause == other.cause &&
                backup == other.backup &&
                at == other.at

        override fun hashCode(): Int = 31 * hashOf(path, cause, at) + backup.hashCode()
    }

    /**
     * Another holder kept the lock on [path] for longer than the wait, in this process or another. [waited] is
     * how long the attempt waited, zero for [tryLock].
     *
     * [holderPid] names the holder: this process's own id when the holder is in this process, on every platform.
     * Another process is named on native Linux and Apple, on the JVM, and on Node.js on Linux, unless its lock belongs
     * to an open file rather than to the process, as kern's own lock on Node.js on Linux does. It is null on Android,
     * on Windows and on Node.js elsewhere. Where it would be null, [singleInstance] reads the pid from its pid file.
     */
    public data class LockBusy(
        override val path: Path,
        val holderPid: Long?,
        val waited: Duration,
    ) : FileError {
        override fun toString(): String = printed(
            "LockBusy",
            "path" to path,
            "holderPid" to holderPid,
            "waited" to waited,
        )
    }

    /**
     * [withRunTemp] found the run temp folder at [path] already claimed: a [withRunTemp] on the same `AppDirs` is still
     * running, in this process or another, or another process holds the same fixed run id. Nothing was created or
     * cleared. [holderPid] names the holder as [LockBusy.holderPid] does.
     */
    public data class RunTempClaimed(
        override val path: Path,
        val holderPid: Long?,
    ) : FileError {
        override fun toString(): String = printed("RunTempClaimed", "path" to path, "holderPid" to holderPid)
    }

    /**
     * The lock on [path] could not be attempted: the file would not open, or the OS refused the call, for the [cause]
     * the platform gave in [exception], if any. Two are equal when [path] and [cause] are, whatever their [exception].
     */
    public data class LockFailed(
        override val path: Path,
        val cause: SystemCause,
        val exception: Throwable?,
    ) : FileError {
        override fun toString(): String = printed(
            "LockFailed",
            "path" to path,
            "cause" to cause,
            "exception" to exception.shownBeside(path),
        )

        override fun equals(other: Any?): Boolean = other is LockFailed && path == other.path && cause == other.cause

        override fun hashCode(): Int = hashOf(path, cause)
    }

    /**
     * A lock still held is no longer on the file at [path]: that file was deleted, or replaced by another, so a new
     * holder can take a lock there and run beside this one. [FileLock.check] and [InstanceLock.check] answer it.
     */
    public data class LockLost(override val path: Path) : FileError {
        override fun toString(): String = printed("LockLost", "path" to path)
    }

    /**
     * A handle on the file at [path] was used after it ended: an [AppendFile] or a [ReadFile] after it was closed, or a
     * [FileOut] after the block it was handed to.
     */
    public data class Closed(override val path: Path) : FileError {
        override fun toString(): String = printed("Closed", "path" to path)
    }

    /**
     * [mirrorTo] was asked to mirror the folder at [path] into the [Writer] whose root is [dst], and [path] is [dst] or
     * lies below it, by the [realPath] of [path], so removing what the source does not hold would delete the source.
     * Nothing was copied or removed.
     */
    public data class MirrorOverlap(
        override val path: Path,
        val dst: Path,
    ) : FileError {
        override fun toString(): String = printed("MirrorOverlap", "path" to path, "dst" to dst)
    }

    /**
     * The folder at [path] is not the one it was. For a [WalkEntry.File], the folder the walk saw it in was moved or is
     * a link by now, and nothing was read. For a [Writer], the folder it was made for is no longer at [path], its real
     * path: it was moved or deleted, or another folder or a link stands there now. Nothing was done, unless a write was
     * under way: what it leaves is in the folder the root went to, as [Writer.writeStreamed] describes.
     */
    public data class FolderReplaced(override val path: Path) : FileError {
        override fun toString(): String = printed("FolderReplaced", "path" to path)
    }

    /**
     * The file at [path] is on [fileSystem], whose files keep their size and times while their text moves, so no watch
     * by the system or by a lookup could tell when it changed. A watch of it answers this once and ends; read such a
     * file on a timer instead, as `TextWatch.Read` in `kern:fs-coroutines` does.
     */
    public data class Unwatchable(
        override val path: Path,
        val fileSystem: PseudoFileSystem,
    ) : FileError {
        override fun toString(): String = printed("Unwatchable", "path" to path, "fileSystem" to fileSystem)
    }

    /**
     * The operating system would not watch the file at [path], or ended a watch it had begun. A watch in
     * `kern:fs-coroutines` answers this and goes on, asking the system again with a growing wait until it watches,
     * as Rust's `notify` answers `ErrorKind::MaxFilesWatch` and leaves the watches it has running. Where it will never
     * watch, as [SystemCause.Unsupported], look the file up on a timer with `Watch.Poll`.
     *
     * @property cause what the refusing call said. Linux's limit on inotify watches or instances is
     *   [SystemCause.NoResources] or [SystemCause.TooManyOpenFiles], although `inotify_add_watch` sets `ENOSPC` for
     *   it; a process out of descriptors is [SystemCause.TooManyOpenFiles]; a folder, or a folder above it, that may
     *   not be read is [SystemCause.Denied]; a path with no folder above it that is there, such as a drive that is not
     *   mounted, is [SystemCause.NotFound]; the JVM on macOS, whose `WatchService` only polls, is
     *   [SystemCause.Unsupported]. A watch the system ended after it began, which gives no reason, is
     *   [SystemCause.Other] with [errno] null.
     * @property errno the number the refusing call set: the C library's errno on Linux and Apple, the Win32 error
     *   `GetLastError` answers on Windows; null where the call gave none, as on the JVM's `WatchService`.
     */
    public data class WatchRefused(
        override val path: Path,
        val cause: SystemCause,
        val errno: Int?,
    ) : FileError {
        override fun toString(): String = printed("WatchRefused", "path" to path, "cause" to cause, "errno" to errno)
    }

    /**
     * [entry], the name a [Writer] was given, is no relative path below its root [folder], for the [problem] given.
     * Nothing was looked up or done. [path] is [folder]. Printed, a NUL in [entry] shows as `\0`, the [entry] shows
     * whole, and only a name in it over 64 characters is cut there and followed by its length in bytes.
     */
    public data class InvalidRelativePath(
        val folder: Path,
        val entry: OsString,
        val problem: RelativePathProblem,
    ) : NameRefused {
        override val path: Path get() = folder

        override fun toString(): String {
            val printed =
                printed("InvalidRelativePath", "folder" to folder, "entry" to entry.namesCutToPrint(), "problem" to problem)
            return printed.replace("${Char(0)}", "\\0")
        }
    }

    /**
     * A write of [path], by a [Writer] or [writeText], [writeBytes] or [copyTo], found [backup] beside it, or beside
     * the target of a link at [path], the old content a killed in-place write copied, so writing now could lose what
     * it holds. Nothing was written. [Writer.restore] or [Writer.discard] it, and the write goes through; with
     * several, [backup] is the oldest.
     */
    public data class PendingBackup(
        override val path: Path,
        val backup: Leftover.Backup,
    ) : WriteFileError {
        override fun toString(): String = printed("PendingBackup", "path" to path, "backup" to backup)
    }

    /**
     * A write of [path] given a [FileStamp] as `unchangedSince` found the file no longer the one it describes: written,
     * replaced or removed since the stamp was taken, as by another process writing it. Nothing was written.
     */
    public data class ChangedSince(override val path: Path) : WriteFileError {
        override fun toString(): String = printed("ChangedSince", "path" to path)
    }

    /**
     * Two entries of a [mirrorTo] source go to one output, [path] in the destination. The entry at [firstRelative],
     * relative to the source, took it first in walk order, and this one was neither copied nor made, nor anything below
     * it, on every run.
     */
    public data class OutputClash(
        override val path: Path,
        val firstRelative: Path,
    ) : FileError {
        override fun toString(): String = printed("OutputClash", "path" to path, "firstRelative" to firstRelative)
    }

    /** A scan of the folder at [path] was asked to read a negative [depth] of levels below it. Nothing was read. */
    public data class NegativeDepth(
        override val path: Path,
        val depth: Int,
    ) : FileError {
        override fun toString(): String = printed("NegativeDepth", "path" to path, "depth" to depth)
    }

    /**
     * A watch of [path] was given [duration] to look or read every so often, which is not positive. Nothing was
     * watched.
     */
    public data class NotPositive(
        override val path: Path,
        val duration: Duration,
    ) : FileError {
        override fun toString(): String = printed("NotPositive", "path" to path, "duration" to duration)
    }
}

/**
 * Where a [FileError.WriteFailed] or [FileError.RestoreFailed] was refused, when that is not its own `path`: the kind
 * of spot, and its [path]. Show a user [path], worded by the kind, such as "could not make the folder $path".
 */
public sealed interface FailedAt {
    /** The path the system refused. */
    public val path: Path

    /**
     * A temp beside the file, `.<name>.<id>.tmp`, that a write renames into place, or the stage `.<name>.<id>.dir`
     * or `.<name>.<id>.link` a folder or a link is built as before it is moved into place.
     */
    public data class Temp(override val path: Path) : FailedAt {
        override fun toString(): String = printed("Temp", "path" to path)
    }

    /** A backup beside the file, `.<name>.<id>.bak`, or the `.bak.part` it is copied into first. */
    public data class Backup(override val path: Path) : FailedAt {
        override fun toString(): String = printed("Backup", "path" to path)
    }

    /** The file a symlink at the error's `path` leads to, which the write goes through to. */
    public data class LinkTarget(override val path: Path) : FailedAt {
        override fun toString(): String = printed("LinkTarget", "path" to path)
    }

    /** A folder on the way to the file, which could not be made. */
    public data class Folder(override val path: Path) : FailedAt {
        override fun toString(): String = printed("Folder", "path" to path)
    }

    /**
     * The lock file that claims a stage while it is built, `.<name>.<id>.lock` beside it, or a run's temp folder while
     * it is used, `.<run id>.lock` beside it.
     */
    public data class Claim(override val path: Path) : FailedAt {
        override fun toString(): String = printed("Claim", "path" to path)
    }
}

/**
 * This result, with [FileError.NotFound] turned into success with [value]; any other error, and a success, are left
 * as they are.
 *
 * ```kotlin
 * val text = settings
 *     .readText()
 *     .orIfNotFound { DEFAULT_SETTINGS }   // a missing file reads as the defaults
 *     .getOrElse { return warn(it) }
 * ```
 *
 * @param value called only on [FileError.NotFound]. A throw from this block is not caught.
 */
public inline fun <S, E : FileError> Result<S, E>.orIfNotFound(value: () -> S): Result<S, E> =
    if (this is Result.Error && error is FileError.NotFound) Ok(value()) else this

/**
 * This result, with [FileError.NotFound] turned into a success holding null; any other error, and a success, are left
 * as they are.
 *
 * ```kotlin
 * val token = (dirs.config / "token").readText().orNullIfNotFound().getOrElse { return warn(it) }
 * if (token == null) println("not logged in")
 * ```
 */
public fun <S, E : FileError> Result<S, E>.orNullIfNotFound(): Result<S?, E> = orIfNotFound<S?, E> { null }

private fun hashOf(
    path: Path,
    cause: SystemCause,
    at: FailedAt? = null,
): Int = 31 * (31 * path.hashCode() + cause.hashCode()) + at.hashCode()

/** Which name [FileError.NameTooLong] found too long. */
public enum class LongName {
    /** A name in the path the call was given, the last one or a folder's on the way to it. */
    Path,

    /** The `.<name>.<id>.bak.part` an in-place write copies the old content into before it becomes the backup. */
    PartialBackup,

    /**
     * The stage `.<name>.<id>.dir` [createDirectoryAtomically] builds the folder in before putting it in place, or the
     * claim `.<name>.<id>.lock` it holds beside the stage while it builds, a byte longer, which is the one counted.
     */
    Stage,

    /** The `.<name>.<id>.link` [switchSymlinkTo] makes beside the link before moving it into place. */
    StagedLink,
}

/** What keeps a string from being a name: what [FileError.InvalidName] found, or [nameProblem] found in one name. */
public enum class NameProblem {
    /** The name is not UTF-8, and this file system or call takes only names in UTF-8, as APFS and wasmtime do. */
    NotUtf8,

    /** A NUL character, which a native file system call reads as the end of the path. */
    Nul,

    /**
     * On Windows, units that are not WTF-8, as a record read from a byte stream may hold: the UTF-16 a Windows call
     * takes would spell another name, a byte outside UTF-8 as U+FFFD, so the call would reach that file instead.
     * Elsewhere any bytes are a name.
     */
    NotWtf8,

    /** Nothing: the empty string. A name of spaces is one name, as POSIX has it. */
    Empty,

    /** `.`, which names the folder it is in. */
    Dot,

    /** `..`, which names the folder above. */
    DotDot,

    /**
     * A path whose last name is `.` or `..`, which [delete], [deleteRecursively] and [moveTo] refuse, at either end of
     * a move, as POSIX `rmdir`, `rename` and `rm` do: removing `dir/sub/..` would remove `dir`.
     */
    DotName,

    /** A `/`, or on Windows a `\`, which would make it more than one name; elsewhere `\` is a character in a name. */
    Separator,

    /**
     * Half of a surrogate pair standing alone in a name typed as a `String`, as a string cut through an emoji has; a
     * whole emoji is fine. A [Path] or an [OsString] holding one names the file whose name holds that unit.
     */
    UnpairedSurrogate,

    /**
     * Longer than 255 bytes in UTF-8. Every fs call refuses a path holding such a name as [FileError.NameTooLong];
     * [singleInstance] refuses a name whose lock file's name `.<name>.lock` would be as [FileError.InvalidName].
     */
    TooLong,

    /**
     * Longer than [MAX_STAGED_NAME_BYTES] and no longer than 255 bytes in UTF-8, as `nameProblem(staged = true)` judges
     * a name: too long for the link or claim the calls [MAX_STAGED_NAME_BYTES] lists make beside it, which they answer
     * as [FileError.NameTooLong].
     */
    TooLongToStage,

    /**
     * Shaped like a copy a write leaves beside its file, such as `.notes.md.<id>.tmp`, which a leftover scan would
     * list as one: what [nameProblem] answers last, and why a [Writer] refuses to make an entry with such a name.
     */
    LeftoverName,

    /** The target [Writer.switchSymlink] was given names the link itself, so following it would only go round. */
    LinksToItself,

    /**
     * On Windows, a name or a symlink target that reads as relative to a drive's current folder, such as `C:notes.txt`
     * or `c:`; elsewhere it is one plain name. As a name, which [nameProblem] and [relativePathProblem] refuse, it
     * would leave the folder it is joined to. As a link's target, refused under WASI on a Windows host too, Windows
     * would store the absolute path that folder gives when the link is made rather than the one given.
     */
    DriveRelative,
}

/** Why [FileError.Refused] refused what is at its path. */
public enum class RefusedBecause {
    /** The `accept` check given to [readText] or [readBytes] answered false. */
    Accept,

    /** Another user owns it. */
    OtherOwner,

    /** Its group or everyone else may write it, so someone besides its owner may change it. */
    OthersMayWrite,

    /**
     * Its group or everyone else may read it, so someone besides its owner may see what it holds: what a private
     * [Writer] refuses of its root and of a file it reads.
     */
    OthersMayRead,
}

/** Why a [WriteMode.Atomic] write would not replace a file by rename. */
public enum class AtomicRefusal {
    /** The file has other hard links, which a rename would cut off: they would keep the old content. */
    OtherHardLinks,

    /** Another user owns the file, and a rename would make it this user's. */
    OtherOwner,

    /** The new file could not be given the old one's group, so a rename would change who may share it. */
    GroupNotKept,

    /** The new file could not be given the old one's ACL or extended attributes, so a rename would lose them. */
    Attributes,

    /**
     * The path is a symlink this platform cannot follow, and a rename would put a regular file in the link's
     * place. Only Windows native answers this.
     */
    Symlink,
}

/**
 * What is at a path. A FIFO, a device or a socket is told apart where the platform says what it is: Linux, Apple, and
 * the JVM on a file system with unix attributes. Android reads the same attribute, which has not been tested on a
 * device. Windows native calls a device such as `NUL` a [CharacterDevice] and a named pipe a [Fifo], and looking one
 * up opens it, so looking up a named pipe connects to its server. Elsewhere each of them is [Other].
 */
public enum class FileType {
    Regular,
    Directory,

    /** A named pipe. */
    Fifo,

    /** A stream of bytes such as `/dev/null`, `/dev/zero` or `/dev/tty`. */
    CharacterDevice,

    /** A disk or partition such as `/dev/sda`. */
    BlockDevice,

    /** A unix domain socket. */
    Socket,

    /**
     * A symlink itself, whatever it leads to: what [fileType] answers with `followLinks = false`, and what [moveTo]
     * answers as the [FileError.NotADirectory] of a folder moved onto a link. [info] and [fileType] by default follow
     * links, so they never answer it.
     */
    Symlink,

    /** Something this platform cannot name, or one it does not tell apart from the others. */
    Other,
}

/** What [found], read at this path, says is there; a type the lookup could not name is asked of the platform. */
internal fun Path.typeOf(found: Found): FileType = if (found.type == FileType.Other) fileTypeAt(this) else found.type

/** What is at [path] as [info] reads it, following symlinks, or [FileType.Other] when the platform cannot say. */
internal fun fileTypeAt(path: Path): FileType = try {
    fileInfoAt(path).type
} catch (_: Exception) {
    FileType.Other
}

/** The type a posix `st_mode` names, the same bits on Linux, Apple and the JVM's `unix:mode`. */
internal fun fileTypeOfMode(mode: Int): FileType =
    ModeType.entries.firstOrNull { it.bits == mode and MODE_TYPE_BITS }?.type ?: FileType.Other

/** Whether a read takes this type: a regular file, or with [streams] a FIFO or a character device too. */
internal fun FileType.isReadable(streams: Boolean): Boolean =
    this == FileType.Regular || streams && (this == FileType.Fifo || this == FileType.CharacterDevice)

private const val MODE_TYPE_BITS = 0xF000

/** The values the [MODE_TYPE_BITS] of a posix mode take, `S_IFIFO` to `S_IFSOCK`, with the type each names. */
private enum class ModeType(val bits: Int, val type: FileType) {
    FIFO(0x1000, FileType.Fifo),
    CHARACTER_DEVICE(0x2000, FileType.CharacterDevice),
    DIRECTORY(0x4000, FileType.Directory),
    BLOCK_DEVICE(0x6000, FileType.BlockDevice),
    REGULAR(0x8000, FileType.Regular),
    SYMLINK(0xA000, FileType.Symlink),
    SOCKET(0xC000, FileType.Socket),
}

/** [path] could not be read or looked up, for what [failure] says, or for no cause kern can name without it. */
internal fun inaccessible(
    path: Path,
    failure: Throwable?,
): FileError.LookupError = failure.unsupportedAt(path)
    ?: failure.notUtf8At(path)
    ?: FileError.Inaccessible(path, failure.causeAt(path), failure)

/** [FileError.InvalidName] when [this] failure is the system refusing a name that is not UTF-8 in [path]. */
internal fun Throwable?.notUtf8At(path: Path): FileError.InvalidName? =
    if (isNotUtf8Refusal()) FileError.InvalidName(path, NameProblem.NotUtf8) else null

/** Listing [folder] failed for what [failure] says; [FileError.UnlistableName] when it holds a name it cannot list. */
internal fun listFailed(
    folder: Path,
    failure: Throwable,
): FileError.LookupError =
    if (failure.isNotUtf8Refusal()) FileError.UnlistableName(folder) else inaccessible(folder, failure)

/** Whether [this] failure is the system refusing a name because it is not UTF-8. */
private fun Throwable?.isNotUtf8Refusal(): Boolean = (this as? OsCallFailure)?.errno == Errno.EILSEQ.valueHere()

/** [FileError.Unsupported] when [this] failure is kern finding it cannot call the system's C library here. */
internal fun Throwable?.unsupportedAt(path: Path): FileError.Unsupported? =
    (this as? NativeUnavailableFailure)?.let { FileError.Unsupported(path, it.why) }

/** Thrown by a call that needs the system's C library where kern cannot reach it, for the reason [why] gives. */
internal class NativeUnavailableFailure(
    val why: NativeUnavailable,
) : IOException("kern cannot call the system's C library here: $why")

/**
 * What [this] failure at [path] says went wrong, or where it names no cause what [linkFailure] finds: the JVM reports a
 * loop at the last name or in a folder above it, and on Windows a link above the root, as a bare FileSystemException.
 */
internal fun Throwable?.causeAt(path: Path): SystemCause {
    val cause = this?.ioCause() ?: SystemCause.Other
    return if (cause == SystemCause.Other) path.linkFailure() ?: cause else cause
}

/**
 * Writing [path] failed, for what [failure] says, or for no cause kern can name without it, refused at [at] when that
 * is another path; [FileError.RestoreFailed] when the write removed the link at [path] and could not put it back.
 */
internal fun writeFailed(
    path: Path,
    failure: Throwable?,
    at: FailedAt? = null,
): FileError.WriteFileError {
    if (failure is LinkNotPutBack) return restoreFailed(path, failure.failure, backup = null)
    if (failure is LinkTargetRefused) return failure.refusal
    return failure.unsupportedAt(path)
        ?: failure.notUtf8At(path)
        ?: FileError.WriteFailed(path, failure.causeAt(at?.path ?: path), failure, at.unlessAt(path))
}

/**
 * The system stored another target than the one asked for a new link, which kern then removed again: [refusal] says
 * why the target was refused.
 */
internal class LinkTargetRefused(
    val refusal: FileError.InvalidName,
) : IOException(refusal.toString())

/**
 * A move removed the link to a folder at its target to replace it, as Windows native has to, then failed, and putting
 * the link back failed for what [failure] says, which holds the move's own failure as suppressed.
 */
internal class LinkNotPutBack(
    val failure: Exception,
) : Exception(failure)

/**
 * Appending to [path] failed for what [failure] says after [written] of its bytes went in: [FileError.PartlyWritten]
 * when any did, else what [writeFailed] answers.
 */
internal fun appendFailed(
    path: Path,
    failure: Throwable,
    written: Long,
): FileError {
    if (written <= 0L) return writeFailed(path, failure)
    return FileError.PartlyWritten(path, written, failure.causeAt(path), (failure as? OsCallFailure)?.errno)
}

/**
 * Undoing a failed in-place write of [path] failed, for what [failure] says, refused at the path [failingAt] marked
 * when that is another path, with [backup] left to restore from.
 */
internal fun restoreFailed(
    path: Path,
    failure: Exception,
    backup: Path?,
): FileError.RestoreFailed {
    (val located = failure, val at) = failure.located()
    return FileError.RestoreFailed(path, located.ioCause(), located, backup, at.unlessAt(path))
}

/** This spot, or null when its path is only another spelling of [path], as [unlessSameAs] judges it. */
private fun FailedAt?.unlessAt(path: Path): FailedAt? = this?.takeIf { it.path.unlessSameAs(path) != null }

/**
 * This path, or null when it is only another spelling of [path], which an error already names. What a symlink at
 * [path] leads to is another path, and stays.
 */
internal fun Path?.unlessSameAs(path: Path): Path? {
    if (this == null || this == path) return null
    if (isSymlink(path)) return this
    return if (oneName() == path.oneName()) null else this
}

/** [failure] of a call kern made on [at], carried up to the error that reports it. */
internal class LocatedFailure(
    val at: FailedAt,
    val failure: Exception,
) : Exception(failure)

/** Runs [block], marking what it throws as a failure at [at], unless a step inside it already named its own spot. */
internal inline fun <T> failingAt(
    at: FailedAt,
    block: () -> T,
): T = try {
    block()
} catch (e: LocatedFailure) {
    throw e
} catch (e: Exception) {
    throw LocatedFailure(at, e)
}

/** A [failure] and the spot it was made on when [failingAt] named one. */
internal data class Located(val failure: Exception, val at: FailedAt?)

/** The failure this exception stands for, and the spot it was made on when [failingAt] named one. */
internal fun Exception.located(): Located =
    if (this is LocatedFailure) Located(failure, at) else Located(this, null)

/** The cause [failure] stands for, read from its type alone, as every fs call that reports one types it. */
@InternalKernApi
public fun SystemCause.Companion.of(failure: Throwable): SystemCause = failure.ioCause()

/** What [this] failure says went wrong, read from its type alone. */
internal fun Throwable.ioCause(): SystemCause = (this as? OsCallFailure)?.ioCause ?: platformCause()

/** The cause the platform's own exception types stand for, [SystemCause.Other] where it has none. */
internal expect fun Throwable.platformCause(): SystemCause

/** A write that stopped for [failure] once the first [written] bytes had gone in. */
internal class Unwritten(
    val written: Long,
    val failure: Exception,
)

/**
 * Writes [size] bytes through [writeOnce], which writes up to `left` of them from `offset` and answers how many, or a
 * negative number when the call failed; [failed] is then asked right after it, and answers why, or null to try again,
 * as after an interrupt. Answers how many went in before it could not go on, and why; [path] names the file there.
 */
internal inline fun writeEvery(
    size: Int,
    path: Path,
    writeOnce: (offset: Int, left: Int) -> Long,
    failed: () -> Exception?,
): Unwritten? {
    var written = 0
    while (written < size) {
        val result = writeOnce(written, size - written)
        when {
            result > 0 -> written += result.toInt()
            // Asked again, it would take nothing again, forever.
            result == 0L -> {
                val left = size - written
                val failure = OsCallFailure(SystemCause.WriteZero, path, "wrote none of the $left bytes left")
                return Unwritten(written.toLong(), failure)
            }
            else -> failed()?.let { return Unwritten(written.toLong(), it) }
        }
    }
    return null
}

/**
 * A failed call kern made to the OS itself on [path], typed from the error code that call set, in [words]; [errno] is
 * that code where it was the C library's errno, and [cause] the platform's own exception where kern typed that one.
 */
internal open class OsCallFailure(
    val ioCause: SystemCause,
    val path: Path,
    val words: String,
    val errno: Int? = null,
    cause: Throwable? = null,
) : IOException("${path.toEscapedString()}: $words", cause) {
    override val message: String get() = super.message.orEmpty()

    // Printed where a caller shows a FileError, which should not name a class internal to this library.
    override fun toString(): String = message
}

/** This failure as an error prints it: [OsCallFailure.words] alone where [named] holds its path, which prints there. */
internal fun Throwable?.shownBeside(vararg named: Path?): Any? {
    if (this !is OsCallFailure) return this
    val own = path.toOsString()
    return if (named.any { it?.toOsString() == own }) words else this
}

/** The [OsCallFailure] [call] threw, or null when it passed. */
internal inline fun failureOrNull(call: () -> Unit): Exception? = try {
    call()
    null
} catch (e: OsCallFailure) {
    e
}
