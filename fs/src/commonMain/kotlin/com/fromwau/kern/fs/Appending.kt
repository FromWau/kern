package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.errorOrNull
import com.fromwau.kern.result.getOrElse
import com.fromwau.kern.result.getOrNull
import com.fromwau.kern.result.map
import com.fromwau.kern.result.mapError
import com.fromwau.kern.result.onError
import com.fromwau.kern.text.InternalKernApi
import com.fromwau.kern.text.encodeUtf8
import kotlin.time.Duration
import kotlin.time.TimeSource

/**
 * Opens this file for appending, creating it and any missing parent folders, and keeps it open until you close
 * the [AppendFile].
 *
 * ```kotlin
 * Path("build.log")
 *     .openAppend()
 *     .flatMap { log -> log.use { it.appendLine("started") } }
 *     .onError { println("not logged: $it") }
 * ```
 *
 * Each [AppendFile.append] lands at the file's end in one write, so lines appended by two processes to one local
 * file never tear each other, unless the system cuts a write short, as on a nearly full disk. A symlink is followed
 * and the file it points at is opened, unless it is one that [writeText] refuses to follow. For a log in a folder of
 * your app, [Writer.openAppend] never follows a link at the name. Under WASI on a Windows host, no program, this one
 * included, can move or delete the file until you close the [AppendFile], as [Reopen] says.
 *
 * @param reopen whether the [AppendFile] keeps the file it opened, [Reopen.Never], or opens the path again once
 *   another tool has moved or deleted that file, [Reopen.WhenMoved].
 * @param ownerOnly leaves the file readable and writable by its owner alone, `600`, before the first append: a new
 *   file is created so, never wider for a moment, and an existing one is narrowed to it, as is each file a
 *   [Reopen.WhenMoved] reopen opens. As for a write's `ownerOnly`, a file this user does not own is
 *   [FileError.WriteFailed], unless the process may change the mode of any file, as root may. Each missing folder made
 *   on the way is `700`, as [createDirectories] makes them with `ownerOnly`. It applies on Linux, Apple, Android and
 *   the JVM on a file system with POSIX permissions, and Windows ignores it.
 * @return the open file; [FileError.NotRegularFile] when a directory, FIFO, device or socket is at the path,
 *   [FileError.Inaccessible] when the path may not be looked up or a link there is refused, the error creating the
 *   parent folders gave, or [FileError.WriteFailed] with the platform's cause when the file would not open or could not
 *   be narrowed. A path ending in `.` or `..` names a folder and is refused as [writeText] refuses it, before any
 *   folder is made, and so is one ending in a separator where no folder is, as [FileError.WriteFailed] with
 *   [SystemCause.IsADirectory].
 */
public fun Path.openAppend(
    reopen: Reopen = Reopen.Never,
    ownerOnly: Boolean = false,
): Result<AppendFile, FileError> = openAppend(reopen, TimeSource.Monotonic, ownerOnly)

/**
 * [openAppend], but a file it makes is `600`, whatever the umask. One already there keeps its mode. For a kern module
 * that decides with [giveAccess] who else may reach the file.
 */
@InternalKernApi
public fun Path.openAppendPrivately(): Result<AppendFile, FileError> =
    openOnce(ownerOnly = false, systemLinkOwners, newMode = OWNER_READ_WRITE)

/** [openAppend], timing [Reopen.WhenMoved.checkEvery] by [time]; [owners] says whose link one at this path is. */
internal fun Path.openAppend(
    reopen: Reopen,
    time: TimeSource,
    ownerOnly: Boolean = false,
    owners: LinkOwners? = systemLinkOwners,
): Result<AppendFile, FileError> = when (reopen) {
    Reopen.Never -> openOnce(ownerOnly, owners)
    is Reopen.WhenMoved -> openOnce(ownerOnly, owners).map { opened ->
        ReopeningAppendFile(opened, reopen, time) { openOnce(ownerOnly, owners) }
    }
}

/**
 * When an [AppendFile] opens its path again, so a log another tool rotates by renaming or deleting it goes on in the
 * new file at the path.
 *
 * Under WASI on a Windows host, no program, this one included, can move or delete a file kern holds open: the rotation
 * fails with `Denied`, nothing is reopened, and the [AppendFile] keeps appending to the file it opened.
 */
public sealed interface Reopen {
    /** The [AppendFile] keeps appending to the file it opened, wherever that file is moved. The default. */
    public data object Never : Reopen

    /**
     * Before an append, at most once per [checkEvery], the [AppendFile] asks [AppendFile.state], and on anything but
     * [AppendState.Same] closes the file and opens the path again, so that append lands in the new file. A file moved
     * between that check and the append still takes it, and so does one deleted then, with which that line is lost;
     * [AppendFile.state] answers [AppendState.Deleted] for it. A failed reopen is that append's error, and the next
     * append tries again. A deleted file is closed before the reopen, so after a failed one [AppendFile.state] answers
     * [AppendState.Deleted] and [AppendFile.lastByte] null. [Duration.ZERO], the default, checks before every append.
     *
     * ```kotlin
     * val log = file.openAppend(Reopen.WhenMoved(onReopen = { opened, _ -> opened.append(header).onError(::warn) }))
     * ```
     *
     * @param onReopen called with the file just opened at the path and the [AppendState] of the file it replaces:
     *   [AppendState.Moved], [AppendState.Deleted], or [AppendState.Unknown] where the platform cannot tell those apart
     *   or the state could not be looked up. It runs after each reopen and before the append that caused it, such as
     *   to write a header first, and appending to it there is appending to the new file. A throw from this block is
     *   not caught, and is thrown from that append, which then appends nothing.
     */
    public class WhenMoved(
        public val checkEvery: Duration = Duration.ZERO,
        public val onReopen: (opened: AppendFile, replaced: AppendState) -> Unit = { _, _ -> },
    ) : Reopen {
        override fun toString(): String = "WhenMoved(checkEvery=$checkEvery)"
    }
}

/**
 * Why no file is opened or made at this path when it ends in a separator, which names a folder: why it cannot be looked
 * up, or [isADirectory] where nothing is, as open(2) answers `EISDIR` when it may create the file. Null when it ends in
 * none, and for what is there, which the caller judges.
 */
internal inline fun Path.refusedAsFile(isADirectory: (SystemCause) -> FileError): FileError? {
    if (!hasTrailingSeparator) return null
    val refused = metadata().errorOrNull() ?: return null
    return if (refused is FileError.NotFound) isADirectory(SystemCause.IsADirectory) else refused
}

/**
 * [openAppend] without reopening: the file now at this path, held open, made `600` first with [ownerOnly]. Without, one
 * it makes asks for [newMode].
 */
private fun Path.openOnce(
    ownerOnly: Boolean,
    owners: LinkOwners?,
    newMode: Int = NEW_FILE_MODE,
): Result<AppendFile, FileError> {
    refusedPath()?.let { return it }
    if (endsInDotName()) return Err(folderWriteError(namedEntry()))
    refusedAsFile { FileError.WriteFailed(this, it, null) }?.let { return Err(it) }
    val created = folderOrNull()?.let { makeFolders(it, pathFolderMode(ownerOnly)) }
    if (created is Result.Error) return created
    repeat(OPEN_ATTEMPTS) {
        val target = openTarget(owners).getOrElse { return Err(it) }
        when (val found = metadata()) {
            is Result.Success -> if (found.value.type != FileType.Regular) {
                return Err(FileError.NotRegularFile(this, typeOf(found.value)))
            }
            is Result.Error -> if (found.error !is FileError.NotFound) return found
        }
        if (isMissingAndSwitchedFrom(target, owners).getOrElse { return Err(it) }) return@repeat
        val opened = openAppendFile(this, target, ownerOnlyFileMode(ownerOnly), newMode)
        if (opened is Result.Success) {
            val isSwitched = isSwitchedFrom(target, owners).getOrElse {
                opened.value.close()
                return Err(it)
            }
            if (!isSwitched) return opened
            // Perhaps made by this open. It stays, as another program may have it open by now.
            opened.value.close()
            return@repeat
        }
        val failed = opened.errorOrNull() as? FileError.WriteFailed ?: return opened
        if (target.followLinks) return opened
        if (failed.cause == SystemCause.NotFound && isSwitchedFrom(target, owners).getOrElse { return Err(it) }) {
            return@repeat
        }
        // A link put at the target since: whose it is, and where it leads, is looked at again.
        if (!failed.exception.isReplacedMeanwhile()) {
            // In a folder such as /tmp, Linux answers an open that may create the file only that it is denied.
            openTarget(owners).onError { return Err(it) }
            return opened
        }
    }
    return Err(FileError.WriteFailed(this, SystemCause.Other, ReplacedMeanwhile(this)))
}

/**
 * A file [openAppend] opened, which every [append] adds to at its end.
 *
 * Nothing here throws, except that an [append] throws what a [Reopen.WhenMoved]'s `onReopen` throws. Use it from one
 * thread at a time, and end it once no call is running, with [finish] where you need to know that what you appended
 * reached the disk, or [close]: an [append] or [lastByte] after either fails with [FileError.Closed]. Closing it again
 * does nothing.
 */
public interface AppendFile : AutoCloseable {
    /** The path the file was opened at, which may name another file or nothing by now: see [state]. */
    public val path: Path

    /**
     * Appends [bytes] at the end of the file in one write, so another process appending to the same local file
     * lands before or after them, never inside. A network file system does not promise that, and neither does a
     * write the system cuts short, as on a nearly full disk: the rest then goes in a second write, after which a
     * line another process appended between the two tears this one.
     *
     * @return [FileError.PartlyWritten] with how many bytes went in when the system refused the rest, such as on a
     *   full disk; [FileError.WriteFailed] with the platform's cause when none did; [FileError.Closed] after [close]
     *   or [finish].
     */
    public fun append(bytes: ByteArray): EmptyResult<FileError>

    /**
     * Forces what was appended to the disk and closes the file, as `fsync` and then `close` do, so a failure either
     * reports is yours to see: a network file system or a disk quota can refuse appends only then. The file is closed
     * whatever the outcome.
     *
     * @return [FileError.WriteFailed] with the cause the platform gave for the sync or the close, the first that
     *   failed; [FileError.Closed] when it was already closed or finished.
     */
    public fun finish(): EmptyResult<FileError>

    /**
     * Closes the file without a word about a failure the system reports only then, so it suits `use {}`. Call [finish]
     * instead where appends must not be lost without notice.
     */
    override fun close()

    /**
     * Whether [path] still names this open file, as [AppendState] describes.
     *
     * @return the state; [FileError.Inaccessible] naming [path] when [path] or the open file could not be looked up
     *   for another reason than nothing being there, such as a folder on the way this process may not search.
     */
    public fun state(): Result<AppendState, FileError>

    /**
     * The last byte of the open file, or null when it is empty; only that byte is read, however long the file. Where
     * the JVM has no /proc, it reads the file at [path] instead.
     *
     * @return [FileError.Inaccessible] when it cannot be read, such as a file this process may only write;
     *   [FileError.Closed] after [close].
     */
    public fun lastByte(): Result<Byte?, FileError>
}

/**
 * Appends [text] as UTF-8 and a line break, `\n`, in one [AppendFile.append], so the line lands whole wherever that
 * call says its bytes do. A `\n` inside [text] is written as it is, in that same write.
 *
 * @return what [AppendFile.append] answers.
 */
public fun AppendFile.appendLine(text: String): EmptyResult<FileError> = append("$text\n".encodeUtf8())

/** What became of the file an [AppendFile] has open, as seen from its [AppendFile.path]. */
public enum class AppendState {
    /** The path still names the open file. */
    Same,

    /** The open file still has a name, but the path names another file or nothing: it was moved or rotated. */
    Moved,

    /** The open file has no name left: it was deleted, and what is appended to it is lost once it is closed. */
    Deleted,

    /**
     * The path no longer names the open file, and whether it was moved or deleted could not be told: on the JVM and
     * Android where neither `/proc/self/fd` nor, as on macOS, `/dev/fd` can be read, and in [Reopen.WhenMoved]'s
     * `onReopen` when looking the file up failed.
     */
    Unknown,

    /** This [AppendFile] was closed, so there is no open file left to compare. */
    Closed,
}

/**
 * The [AppendState] of an open file whose key is [opened], given whether it has no name left ([deleted], null where
 * the platform cannot tell) and the key of what its path names now, null for nothing.
 */
internal fun appendStateOf(
    deleted: Boolean?,
    keyAtPath: FileKey?,
    opened: FileKey,
): AppendState = when {
    // Gone from every name, whatever name reached it: unlike a read, a magic link changes nothing here.
    deleted == true -> AppendState.Deleted
    keyAtPath == opened -> AppendState.Same
    deleted == null -> AppendState.Unknown
    else -> AppendState.Moved
}

/**
 * Opens [path], which is a regular file or nothing, for appending, where [target] says it lands. With [permissions], a
 * file the open creates is never wider than them, and the file gets them before it is handed over, where the platform
 * has POSIX permissions; without, a file the open creates asks for [newMode], which the umask narrows.
 */
internal expect fun openAppendFile(
    path: Path,
    target: WriteTarget = WriteTarget(path, followLinks = true),
    permissions: Int?,
    newMode: Int = NEW_FILE_MODE,
): Result<AppendFile, FileError>

/**
 * An [AppendFile] that opens its path again with [openAgain], as [reopen] describes, timing its checks by [time].
 * [state] and [lastByte] describe the file open now.
 */
internal class ReopeningAppendFile(
    private var open: AppendFile,
    private val reopen: Reopen.WhenMoved,
    private val time: TimeSource,
    private val openAgain: () -> Result<AppendFile, FileError>,
) : AppendFile {
    override val path: Path get() = open.path

    private var lastCheck = time.markNow()

    // Set by a reopen that failed, so the next append tries again whatever checkEvery says.
    private var reopenFailed = false

    // Set once a deleted file is closed before its reopen succeeds: nothing is open until one does.
    private var deletedAndClosed = false

    private var closed = false

    override fun append(bytes: ByteArray): EmptyResult<FileError> {
        if (closed) return Err(FileError.Closed(path))
        if (reopenFailed || lastCheck.elapsedNow() >= reopen.checkEvery) {
            lastCheck = time.markNow()
            val state = state()
            if (state != Ok(AppendState.Same)) {
                // A moved file is closed only once the reopen succeeds, so a failure leaves this AppendFile on it. A
                // deleted one has nothing left to keep, and on Windows its open handle keeps the name from being made
                // again until closed.
                if (state == Ok(AppendState.Deleted) && !deletedAndClosed) {
                    open.close()
                    deletedAndClosed = true
                }
                val reopened = when (val opened = openAgain()) {
                    is Result.Success -> opened.value
                    is Result.Error -> {
                        reopenFailed = true
                        return opened
                    }
                }
                reopenFailed = false
                if (!deletedAndClosed) open.close()
                deletedAndClosed = false
                open = reopened
                reopen.onReopen(reopened, state.getOrNull() ?: AppendState.Unknown)
            }
        }
        return open.append(bytes)
    }

    override fun state(): Result<AppendState, FileError> = when {
        closed -> Ok(AppendState.Closed)
        deletedAndClosed -> Ok(AppendState.Deleted)
        else -> open.state()
    }

    // A deleted file closed before its reopen took its content with it.
    override fun lastByte(): Result<Byte?, FileError> = when {
        closed -> Err(FileError.Closed(path))
        deletedAndClosed -> Ok(null)
        else -> open.lastByte()
    }

    override fun finish(): EmptyResult<FileError> {
        if (closed) return Err(FileError.Closed(path))
        closed = true
        return if (deletedAndClosed) Ok(Unit) else open.finish()
    }

    override fun close() {
        closed = true
        if (!deletedAndClosed) open.close()
    }
}

/** [file], opened by a stage's writer, its errors naming each path in the stage as [shown] names it once placed. */
internal class ShownAppendFile(
    internal val file: AppendFile,
    private val shown: (FileError) -> FileError,
) : AppendFile by file {
    override fun append(bytes: ByteArray): EmptyResult<FileError> = file.append(bytes).mapError(shown)

    override fun state(): Result<AppendState, FileError> = file.state().mapError(shown)

    override fun lastByte(): Result<Byte?, FileError> = file.lastByte().mapError(shown)

    override fun finish(): EmptyResult<FileError> = file.finish().mapError(shown)
}
