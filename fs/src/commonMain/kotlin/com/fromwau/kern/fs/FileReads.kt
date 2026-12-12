package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.errorOrNull
import com.fromwau.kern.result.flatMap
import com.fromwau.kern.result.getOrElse
import com.fromwau.kern.result.getOrNull
import com.fromwau.kern.result.map
import com.fromwau.kern.text.InternalKernApi
import com.fromwau.kern.text.MAX_NAME_BYTES
import com.fromwau.kern.text.decodeUtf8
import com.fromwau.kern.text.hasUnpairedSurrogate
import com.fromwau.kern.text.utf8Size
import kotlin.time.Instant
import kotlinx.io.buffered
import kotlinx.io.files.FileMetadata
import kotlinx.io.files.Path
import kotlinx.io.readByteArray

/** Whether anything is at this path, following symlinks. Also `false` when the path cannot be looked up. */
public fun Path.exists(): Boolean = refusedPath() == null && followedExists(this)

/**
 * The whole file as UTF-8 text, read the way [readBytes] reads it; bytes that are not valid UTF-8 read as
 * U+FFFD. Use [readBytes] to decode the file some other way, or to refuse one that is not UTF-8.
 *
 * @param maxBytes the largest file read, in bytes; a larger one is [FileError.TooLarge]. Null reads the whole
 *   file, however large.
 * @param trusted refuses a file someone besides you may change, or one in a folder they may change, as [readBytes]
 *   refuses it.
 * @param streams reads a FIFO or a character device too, to its end, as [readBytes] reads it.
 * @param accept asked about the file once it is open, before any of it is read, as [readBytes] asks it. A throw from
 *   this block is not caught, and is thrown from this call with the file closed.
 */
public fun Path.readText(
    maxBytes: Long? = null,
    trusted: Boolean = false,
    streams: Boolean = false,
    accept: ((FileInfo) -> Boolean)? = null,
): Result<String, FileError.ReadFileError> = readBytes(maxBytes, trusted, streams, accept).map { it.decodeUtf8() }

/**
 * The whole file as bytes. A directory, FIFO, device or socket is [FileError.NotRegularFile] and is never
 * opened, since opening a FIFO blocks until something writes to it; on Windows, where looking at a named pipe takes
 * one of its server's instances, the open comes first and what it opened decides. [streams] lets a FIFO or a
 * character device in.
 *
 * ```kotlin
 * val bytes = file
 *     .readBytes(maxBytes = 1_048_576, accept = { it.ownedByMe != false })
 *     .getOrElse { return warn(it) }
 * ```
 *
 * @param maxBytes the largest file read, in bytes; a larger one is [FileError.TooLarge]. Null reads the whole
 *   file, however large.
 * @param trusted refuses a file someone besides you may change: another user owns it, or its group or everyone else may
 *   write it. That is judged on the file this call opened, as [accept] is. It refuses the same way the folder the path
 *   sits in and, for a link, the folder the file it leads to really sits in, since whoever may write a folder can swap
 *   the file for their own. Either is [FileError.Refused] naming the file or folder, with this path as its `asked` and
 *   [FileError.Refused.why] saying which, and nothing is read. Windows, which says neither, refuses nothing.
 * @param streams true also reads a FIFO or a character device, such as `/dev/stdin` or `/dev/null`, to its end.
 *   Opening a FIFO waits until something opens it for writing, and the read lasts until every writer has closed it,
 *   so this call may block for as long as that takes. A stream has no size up front, so [maxBytes] is checked as it
 *   is read: once more than that arrives, it is [FileError.TooLarge]. Give it for an endless device such as
 *   `/dev/zero`. A folder, a socket and a block device stay [FileError.NotRegularFile], since a block device holds a
 *   whole disk rather than a stream. [trusted] judges the folder before the open and the FIFO or device itself once
 *   it is open, so after its writer came. Windows native reads a named pipe such as `\\.\pipe\name`, though with
 *   [trusted], whose look-up before the open connects to the pipe, one with a single instance is busy by then; and,
 *   unverified on Windows, a device such as `NUL` or `COM1`.
 * @param accept asked about the file this call opened, as [info] would describe it, before any of it is read. False
 *   is [FileError.Refused] with that info, and nothing is read. The info is the open file's own, so a file swapped in
 *   at the path after the open is never the one described, and a file deleted or replaced after the open is read as
 *   it was opened. A file [trusted] refused is never passed to it. A throw from this block is not caught, and is thrown
 *   from this call with the file closed.
 */
public fun Path.readBytes(
    maxBytes: Long? = null,
    trusted: Boolean = false,
    streams: Boolean = false,
    accept: ((FileInfo) -> Boolean)? = null,
): Result<ByteArray, FileError.ReadFileError> =
    openJudged(trusted, streams, accept).flatMap { readOpened(it, maxBytes) }

/**
 * Opens this file, or with [streams] the FIFO or character device, for [readBytes], [readPrefix] and [openRead]: with
 * [typeFirst] what is no readable file is refused before the open, looked up through [lookUp], and without it by the
 * open; a folder [trusted] refuses is refused before the open, and the opened file is judged by [openChecked].
 */
internal fun Path.openJudged(
    trusted: Boolean,
    streams: Boolean,
    accept: ((FileInfo) -> Boolean)?,
    typeFirst: Boolean = typeBeforeOpen,
    lookUp: (Path) -> FileMetadata? = ::followedMetadataOrNull,
): Result<FileSource, FileError.ReadFileError> {
    val refused = if (typeFirst) readableMetadata(streams, lookUp).errorOrNull() else refusedPath()?.error
    if (refused != null) return Err(refused)
    if (trusted) untrustedFolder()?.let { return Err(it) }
    return openChecked(accept, trusted, streams)
}

/**
 * Whether a read looks up what is at its path before opening it. Where opening a FIFO waits for its writer, the look-up
 * keeps one from being opened without `streams`. On Windows it is skipped: looking at a named pipe connects to it as a
 * client and takes one of its server's instances, and the open types the handle it got instead.
 */
internal expect val typeBeforeOpen: Boolean

/**
 * [FileError.Refused] for the folder this file sits in, or for the one the file a link here leads to really sits in,
 * when someone besides this user may change it, since whoever may write a folder can swap the file for their own.
 */
internal fun Path.untrustedFolder(): FileError.ReadFileError? {
    val real = canonicalPath().getOrElse { error ->
        if (info().getOrNull()?.sitsInNoFolder() == true) null else return error
    }
    for (folder in listOfNotNull(folderOrDot(), real?.parent).distinct()) {
        val info = folder.info().getOrElse { return it }
        info.untrustedAt(folder, asked = this)?.let { return it }
    }
    return null
}

/**
 * Whether a file whose real path cannot be had may sit in no folder: a deleted file still open, or a pipe, socket or
 * device, as reached through `/proc/self/fd/N` or `/dev/stdin`. Any other file may sit in a folder others write.
 */
private fun FileInfo.sitsInNoFolder(): Boolean = links == 0 || type != FileType.Regular && type != FileType.Directory

/**
 * Up to [maxBytes] from the start of the file, all of it when it is shorter, so a file larger than that is never
 * [FileError.TooLarge]. The file is opened and judged as [readBytes] opens and judges it.
 *
 * ```kotlin
 * val head = image.readPrefix(maxBytes = 8).getOrElse { return warn(it) }
 * if (!head.contentEquals(PNG_SIGNATURE)) println("$image is no PNG")
 * ```
 *
 * @param maxBytes how many bytes to read at most; zero or less reads none.
 * @param trusted refuses a file someone besides you may change, or one in a folder they may change, as [readBytes]
 *   refuses it.
 * @param streams reads a FIFO or a character device too, as [readBytes] reads it, until [maxBytes] came or it ends.
 * @param accept asked about the file once it is open, before any of it is read, as [readBytes] asks it. A throw from
 *   this block is not caught, and is thrown from this call with the file closed.
 * @return the bytes; or what [readBytes] answers for a file it would not read.
 */
public fun Path.readPrefix(
    maxBytes: Long,
    trusted: Boolean = false,
    streams: Boolean = false,
    accept: ((FileInfo) -> Boolean)? = null,
): Result<ByteArray, FileError.ReadFileError> =
    openReadFile(trusted, streams, accept).flatMap { opened -> opened.use { it.prefix(maxBytes) } }

/**
 * Opens this file with [open], by default as [openSource] opens it, and hands it on once [trusted], [private] and
 * [accept] took the opened file, as [refusalOf] judges it naming it [named]; a refused file is closed. Every judged
 * read opens here, so the file is judged before its size is. [onOpened] runs right after the open.
 */
internal fun Path.openChecked(
    accept: ((FileInfo) -> Boolean)?,
    trusted: Boolean,
    streams: Boolean,
    onOpened: () -> Unit = {},
    private: Boolean = false,
    named: Path? = null,
    open: () -> Result<FileSource, FileError.ReadFileError> = { openSource(streams) },
): Result<FileSource, FileError.ReadFileError> = open().flatMap { opened ->
    onOpened()
    val refusal = if (accept == null && !trusted && !private) {
        null
    } else {
        try {
            refusalOf(opened, trusted, accept, private, named)
        } catch (e: Throwable) {
            opened.closeQuietly()
            throw e
        }
    }
    if (refusal == null) {
        Ok(opened)
    } else {
        opened.closeQuietly()
        Err(refusal)
    }
}

/**
 * [FileError.Refused] when the file [opened] holds is untrusted while [trusted] asks for a trusted one, or one others
 * may read when [private] asks for a private one, or when [accept] refuses it after that, naming that file as [named],
 * or where this path really leads when null, and this path as asked; why its info could not be had; or null. A file
 * deleted or replaced once opened is judged, and read, as it was opened.
 */
internal fun Path.refusalOf(
    opened: FileSource,
    trusted: Boolean,
    accept: ((FileInfo) -> Boolean)?,
    private: Boolean,
    named: Path?,
): FileError.ReadFileError? {
    val file = named ?: canonicalPath().getOrNull() ?: this
    val info = try {
        opened.info()
    } catch (e: Exception) {
        return if (e.causeAt(this) == SystemCause.NotFound) FileError.NotFound(this) else inaccessible(this, e)
    }
    val judged = when {
        private -> info.unprivateAt(file, asked = this)
        trusted -> info.untrustedAt(file, asked = this)
        else -> null
    }
    if (judged != null) return judged
    if (accept == null || accept(info)) return null
    return FileError.Refused(file, info, RefusedBecause.Accept, this)
}

/**
 * Reads [opened], this file, whole and closes it: [FileError.TooLarge] when its open size is past [maxBytes], before
 * any of it is read, or once it holds more than that. A close that fails changes nothing, as with Rust's `fs::read`:
 * every byte was read by then, and a file open only for reading has no write left for the close to report.
 */
internal fun Path.readOpened(
    opened: FileSource,
    maxBytes: Long?,
): Result<ByteArray, FileError.ReadFileError> = try {
    opened
        .buffered()
        .closingQuietly { source ->
            // Asked of the open file first, so a file far too large is refused by its size, not read up to the limit.
            val size = if (maxBytes == null) null else opened.sizeOrNull()
            // The file can grow or be replaced after the size check, so the limit bounds the read as well. Below zero
            // no byte fits, so even an empty stream is too large, as an empty file is.
            val tooMany = if (maxBytes == null || maxBytes == Long.MAX_VALUE) null else maxOf(maxBytes + 1, 0)
            when {
                maxBytes != null && size != null && size > maxBytes -> Err(FileError.TooLarge(this, maxBytes, size))
                maxBytes != null && tooMany != null && source.request(tooMany) ->
                    Err(FileError.TooLarge(this, maxBytes, tooMany))
                else -> Ok(source.readByteArray())
            }
        }
} catch (e: Exception) {
    Err(inaccessible(this, e))
}

/** What [block] answers for this source, which is closed afterwards with a close that throws ignored. */
private inline fun <S : AutoCloseable, T> S.closingQuietly(block: (S) -> T): T {
    try {
        return block(this)
    } finally {
        closeQuietly()
    }
}

/** The size of the file open here, or null when it cannot be looked up, which the read then answers for. */
private fun FileSource.sizeOrNull(): Long? = try {
    info().size
} catch (_: Exception) {
    null
}

/**
 * What is at this path, read in one lookup.
 *
 * ```kotlin
 * if (entry.fileType(followLinks = false) == Ok(FileType.Symlink)) {
 *     entry.delete().onError { println("link not removed: $it") }   // the link, never what it leads to
 * }
 * ```
 *
 * @param followLinks true answers what a symlink at this path finally leads to, so never [FileType.Symlink]. False
 *   answers [FileType.Symlink] for any link, one whose target is missing or that goes round included, and what is
 *   there for anything else; links among the folders above are followed either way. Windows native, unverified, names
 *   a junction a link too, and a cloud placeholder or deduplicated file the file or folder it holds.
 * @return the type; [FileError.NotFound] when nothing is there, or [FileError.Inaccessible] when it may not be looked
 *   up, a loop of links included when they are followed.
 */
public fun Path.fileType(followLinks: Boolean = true): Result<FileType, FileError> {
    if (followLinks) return metadata().map { typeOf(it) }
    refusedPath()?.let { return it }
    return try {
        ownFileTypeAt(this)?.let { Ok(it) } ?: Err(FileError.NotFound(this))
    } catch (e: Exception) {
        Err(inaccessible(this, e))
    }
}

/**
 * The size in bytes of the file at this path, following symlinks. Anything but a regular file is
 * [FileError.NotRegularFile].
 */
public fun Path.fileSize(): Result<Long, FileError> = readableMetadata().map { it.size }

/**
 * [metadata] for a regular file at this path, or with [streams] a FIFO or character device; anything else is
 * [FileError.NotRegularFile] naming what it is.
 */
internal fun Path.readableMetadata(
    streams: Boolean = false,
    lookUp: (Path) -> FileMetadata? = ::followedMetadataOrNull,
): Result<FileMetadata, FileError.ReadFileError> =
    metadata(lookUp).flatMap { metadata ->
        val type = typeOf(metadata)
        if (type.isReadable(streams)) Ok(metadata) else Err(FileError.NotRegularFile(this, type))
    }

/**
 * When the file, folder or other entry at this path was last written, following symlinks, to the precision the
 * file system keeps.
 */
public fun Path.modifiedAt(): Result<Instant, FileError> = info().map { it.modifiedAt }

/**
 * This directory's entries, as full paths in name order. An entry is listed as it is, so a symlink appears as
 * itself and is not followed. A file, FIFO, device or socket at this path is [FileError.NotADirectory].
 */
public fun Path.list(): Result<List<Path>, FileError> = listWith(fileCalls)

/** [list] through [calls]. */
internal fun Path.listWith(calls: FileCalls): Result<List<Path>, FileError> = metadata().flatMap { metadata ->
    if (!metadata.isDirectory) {
        Err(FileError.NotADirectory(this, typeOf(metadata)))
    } else {
        try {
            Ok(calls.list(this).sortedBy { it.name })
        } catch (e: Exception) {
            Err(inaccessible(this, e))
        }
    }
}

/**
 * Metadata for this path, following symlinks; [FileError.NotFound] only when nothing is really there. [lookUp] is
 * the first look at the path.
 */
internal fun Path.metadata(
    lookUp: (Path) -> FileMetadata? = ::followedMetadataOrNull,
): Result<FileMetadata, FileError.LookupError> {
    refusedPath()?.let { return it }
    val found = lookUp(this)
    // kotlinx-io's JVM lookup reads a file deleted halfway through it as neither file nor folder, so only the probe,
    // which sees the path at one moment, says what such an answer is.
    if (found != null && (found.isRegularFile || found.isDirectory)) return Ok(found)

    return when (val probe = probePath(this)) {
        is PathProbe.Present -> Ok(probe.metadata)
        PathProbe.Absent -> Err(FileError.NotFound(this))
        is PathProbe.Denied -> Err(inaccessible(this, probe.failure))
    }
}

/**
 * Why this path, there a moment ago, failed with [failure]: [FileError.NotFound] when the failure says so or it has
 * gone since, otherwise [FileError.Inaccessible]. A failure naming no cause takes looking it up again to tell apart.
 */
internal fun Path.inaccessibleUnlessGone(failure: Exception): Result<Nothing, FileError.LookupError> {
    // Not looked up again: a file renamed into place since would turn this NotFound into Inaccessible.
    if (failure.ioCause() == SystemCause.NotFound) return Err(FileError.NotFound(this))
    return metadata().flatMap { Err(inaccessible(this, failure)) }
}

/**
 * The error every fs call answers for this path before the system sees it, or null for a path it hands on:
 * [FileError.Unsupported] where kern cannot call the system's C library at all, as in a browser; the empty path is
 * [FileError.NotFound], since each platform reads it its own way, some as the working directory; a path holding a NUL,
 * half of a surrogate pair or a letter the platform cannot spell is [FileError.InvalidName]; and one with a name in it
 * longer than 255 bytes in UTF-8 is [FileError.NameTooLong] with [LongName.Path].
 */
@InternalKernApi
public fun Path.pathError(): FileError.LookupError? = unsupportedHere(this)
    ?: if (toString().isEmpty()) FileError.NotFound(this) else refusedName()?.error

/** [pathError] as the error result every public call returns for it. */
@OptIn(InternalKernApi::class)
internal fun Path.refusedPath(): Err<FileError.LookupError>? = pathError()?.let(::Err)

/** [FileError.Unsupported] for [path] where kern cannot call the system's C library from this runtime, else null. */
internal expect fun unsupportedHere(path: Path): FileError.Unsupported?

/**
 * [FileError.InvalidName] for a path holding a NUL, which a native call reads as the end of the path and so would
 * reach another file, half of a surrogate pair, which the JVM and native write as different names, or a letter this
 * platform cannot spell for the file system, or
 * [FileError.NameTooLong] for one with a name longer than [LONGEST_NAME_BYTES]; null otherwise. A symlink's target,
 * which may be empty, is checked by this alone.
 */
internal fun Path.refusedName(): Err<FileError.LookupError>? {
    val text = toString()
    if (NUL in text) return Err(FileError.InvalidName(this, NameProblem.Nul))
    if (text.hasUnpairedSurrogate()) return Err(FileError.InvalidName(this, NameProblem.UnpairedSurrogate))
    if (text.isUnencodablePath()) return Err(FileError.InvalidName(this, NameProblem.Unencodable))
    val longest = generateSequence(this) { it.parent }.maxOf { it.name.utf8Size() }
    return if (longest <= LONGEST_NAME_BYTES) null else Err(FileError.NameTooLong(this, LongName.Path, longest))
}

internal const val NUL = '\u0000'

/** Whether this platform cannot spell [this] path for the file system, as the JVM cannot spell `ö` under `LANG=C`. */
internal expect fun String.isUnencodablePath(): Boolean

/** The longest file or folder name, in UTF-8 bytes, kern accepts; a longer one is [FileError.NameTooLong]. */
public const val LONGEST_NAME_BYTES: Int = MAX_NAME_BYTES
