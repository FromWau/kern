package com.fromwau.kern.logger.file

import com.fromwau.kern.fs.AppendFile
import com.fromwau.kern.fs.FileError
import com.fromwau.kern.fs.FileInfo
import com.fromwau.kern.fs.FileLock
import com.fromwau.kern.fs.FileType
import com.fromwau.kern.fs.Writer
import com.fromwau.kern.fs.fileType
import com.fromwau.kern.fs.info
import com.fromwau.kern.fs.moveTo
import com.fromwau.kern.fs.openAppendPrivately
import com.fromwau.kern.fs.realPath
import com.fromwau.kern.fs.tryLock
import com.fromwau.kern.fs.tryLockOwnerOnly
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.flatMap
import com.fromwau.kern.result.getOrElse
import com.fromwau.kern.result.getOrNull
import com.fromwau.kern.result.map
import com.fromwau.kern.result.onError

/**
 * How a [FileSink] keeps its log small by itself: before an entry that would take the file past [maxBytes], `app.log`
 * becomes `app.log.1`, `app.log.1` becomes `app.log.2`, and so on up to [keep], whose old file is replaced.
 *
 * ```kotlin
 * FileSink(state, "app.log", rolling = Rolling(maxBytes = 10_000_000, keep = 5))   // at most about 60 MB
 * ```
 *
 * `Logger.configure` refuses a value below 1 as `ConfigError.Invalid`. A sink you write to without a logger does not
 * roll with one.
 *
 * @param maxBytes the size no file is to pass. An entry larger than this gets a file of its own.
 * @param keep how many numbered files stay beside the log. Files with a higher number are left alone.
 */
public data class Rolling(
    public val maxBytes: Long,
    public val keep: Int,
) {
    /** Why this cannot be done, or null when it can. */
    internal val problem: String?
        get() = when {
            maxBytes < 1 -> "rolling needs a maxBytes of at least 1, was $maxBytes"
            keep < 1 -> "rolling needs to keep at least 1 file, was $keep"
            else -> null
        }
}

/** The files a roll moves, reached as the sink reaches its log. */
internal interface RollCalls {
    /** What is at the log, number 0, or at the file [number] beside it. */
    fun info(number: Int): Result<FileInfo, FileError>

    /** Opens the file at number 1, which is there and is not written. */
    fun openRolled(): Result<AppendFile, FileError>

    /** The log and its numbered files where they are now, for one roll. */
    fun files(): Result<NumberedFiles, FileError>
}

/** A log, number 0, and the files numbered beside it. */
internal interface NumberedFiles {
    /** Where the file [number] is. */
    fun path(number: Int): Path

    /** What is at the file [number] itself, a link not followed; null for nothing. */
    fun typeOf(number: Int): Result<FileType?, FileError>

    /** Renames the file [from] to [to], replacing what is there. */
    fun move(
        from: Int,
        to: Int,
    ): EmptyResult<FileError>

    /** The lock on `.app.log.lock`, which keeps two processes from rolling one log at once. */
    fun tryLock(): Result<FileLock, FileError>
}

/** [RollCalls] on the log at [path]. The numbered files lie beside the file a link there leads to. */
internal class PathRollCalls(private val path: Path) : RollCalls {
    override fun info(number: Int): Result<FileInfo, FileError> = path.numbered(number).info()

    override fun openRolled(): Result<AppendFile, FileError> = path.numbered(1).openAppendPrivately()

    override fun files(): Result<NumberedFiles, FileError> = path.realPath().map { PathFiles(it) }

    private class PathFiles(private val log: Path) : NumberedFiles {
        override fun path(number: Int): Path = log.numbered(number)

        override fun typeOf(number: Int): Result<FileType?, FileError> =
            path(number).fileType(followLinks = false).orNullIfMissing()

        override fun move(
            from: Int,
            to: Int,
        ): EmptyResult<FileError> = path(from).moveTo(path(to))

        override fun tryLock(): Result<FileLock, FileError> {
            val lockFile = log.withName(OsString(".") + log.lastName() + LOCK_SUFFIX)
            return if (log.info().locksForOwner()) lockFile.tryLockOwnerOnly() else lockFile.tryLock()
        }
    }
}

/** [RollCalls] on the log [name] below [writer]'s root. */
internal class WriterRollCalls(
    private val writer: Writer,
    private val name: String,
) : RollCalls, NumberedFiles {
    override fun info(number: Int): Result<FileInfo, FileError> =
        writer.info(nameOf(number), followLinks = false).flatMap { found ->
            // A link counts as nothing there, since the writer replaces it by a new file.
            if (found.type == FileType.Symlink) Err(FileError.NotFound(path(number))) else Ok(found)
        }

    override fun openRolled(): Result<AppendFile, FileError> = writer.openAppendPrivately(nameOf(1))

    override fun files(): Result<NumberedFiles, FileError> = Ok(this)

    private fun nameOf(number: Int): String = if (number == 0) name else name + numberSuffix(number)

    override fun path(number: Int): Path = writer.root / nameOf(number)

    override fun typeOf(number: Int): Result<FileType?, FileError> =
        writer.info(nameOf(number), followLinks = false).map { it.type }.orNullIfMissing()

    override fun move(
        from: Int,
        to: Int,
    ): EmptyResult<FileError> = writer.move(nameOf(from), nameOf(to))

    override fun tryLock(): Result<FileLock, FileError> {
        val last = Path(name).nameOrNull()?.toString().orEmpty()
        val lockName = name.removeSuffix(last) + "." + last + LOCK_SUFFIX
        return if (info(number = 0).locksForOwner()) writer.tryLockOwnerOnly(lockName) else writer.tryLock(lockName)
    }
}

/**
 * Makes room at number 1 and moves the log there. A move takes only a free number, but for the last one: with none
 * free, the file [keep] is replaced. So a crash or a failure between two moves loses no file, and the next call goes
 * on where it stopped. Anything at a number but a file or a link is left alone and is [FileError.NotRegularFile].
 */
internal fun NumberedFiles.shift(keep: Int): EmptyResult<FileError> {
    var free = keep
    for (number in 1..keep) {
        val there = typeOf(number).getOrElse { return Err(it) }
        if (there == null) {
            free = number
            break
        }
        if (there != FileType.Regular && there != FileType.Symlink) {
            return Err(FileError.NotRegularFile(path(number), there))
        }
    }
    for (number in free downTo 1) move(from = number - 1, to = number).onError { return Err(it) }
    return Ok(Unit)
}

/**
 * Whether only the owner may open the lock of this log: whoever can open it can hold it, and so stop every roll. The
 * lock of a log that others may write keeps the mode it has, as they may roll too.
 */
private fun Result<FileInfo, FileError>.locksForOwner(): Boolean =
    getOrNull()?.permissions?.othersMayWrite == false

private fun Path.numbered(number: Int): Path = if (number == 0) this else withName(lastName() + numberSuffix(number))

// The path of a file that is open always ends in its name.
private fun Path.lastName(): OsString = nameOrNull() ?: OsString("")

private fun Result<FileType, FileError>.orNullIfMissing(): Result<FileType?, FileError> =
    if (this is Result.Error && error is FileError.NotFound) Ok(null) else this

private fun numberSuffix(number: Int) = ".$number"

private const val LOCK_SUFFIX = ".lock"
