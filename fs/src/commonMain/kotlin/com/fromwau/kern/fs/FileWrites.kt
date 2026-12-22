package com.fromwau.kern.fs

import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.host.hostOs
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.entry
import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.errorOrNull
import com.fromwau.kern.result.flatMap
import com.fromwau.kern.result.fold
import com.fromwau.kern.result.getOrElse
import com.fromwau.kern.result.getOrNull
import com.fromwau.kern.result.map
import com.fromwau.kern.result.onError
import com.fromwau.kern.text.InternalKernApi
import com.fromwau.kern.text.encodeUtf8
import kotlin.time.Instant
import kotlinx.io.RawSink
import kotlinx.io.RawSource
import kotlinx.io.Sink
import kotlinx.io.Source
import kotlinx.io.buffered

/**
 * Replaces this file's content with [text] as UTF-8, creating the file and any missing parent folders, by rename
 * or in place as [mode] decides. The folders are made as [createDirectories] makes them, every level the path passes
 * through as written, so `dir / "a" / ".." / "f"` makes `dir/a` and writes `dir/f`.
 *
 * **By rename.** The content goes into `.<name>.<id>.tmp` beside the file, is forced to disk and renamed over
 * the file, so readers see the old content or the new and never part of it. A failure, or a killed process,
 * leaves the file as it was, plus at most that temp file, which [leftovers] finds. The new file takes the old
 * one's permissions, group, ACL and extended attributes, but other hard links keep the old content, this user owns
 * it, and timestamps start fresh, unless [modifiedAt] gives the modification time.
 *
 * **In place.** The old content is copied to `.<name>.<id>.bak.part` beside the file and, once complete, renamed to
 * the backup `.<name>.<id>.bak`; then the file itself is written, so its inode, owner and links stay. A failed write
 * copies the backup's content back into the file, which keeps all of these; when that fails too, the result is
 * [FileError.RestoreFailed] and [leftovers] finds the backup. Readers can see the file half-written, and only one
 * such write may run on a file at a time.
 *
 * A [Leftover.Backup] of the file beside it, beside its target for a write through a link, stops the write until a
 * [Writer.restore] or [Writer.discard] deals with it, as a [Writer] write stops. [openAppend] is never stopped.
 *
 * Either way the write needs write permission on the folder, and a file this process may not read or write is
 * refused before anything changes. Anything at the path that is not a regular file is [FileError.NotRegularFile].
 * A rename takes every name up to 255 bytes: for a name too long for `.<name>.<id>.tmp`, more than 213 bytes, or one
 * the file system refuses as too long, the temp is `.<id>.tmp`, which [leftoversIn] finds as a [Leftover.UnnamedTemp].
 * The partial backup is 47 bytes longer than the file's name, so an in-place write of an existing file takes names of
 * up to 208 bytes, and a longer one is [FileError.NameTooLong] before anything is created. A [WriteMode.Auto] write
 * that has made its temp and then has to write in place deletes the temp before answering it.
 *
 * A path ending in `.` or `..` names a folder by name alone, so its write is refused before anything is made:
 * [FileError.NotRegularFile] when that folder is there, [FileError.NotADirectory] naming the entry when a file or
 * anything else is there in its place, and [FileError.NotFound] when nothing is.
 *
 * A write through a symlink lands at its target and the link stays. A link whose target is missing, or a chain of
 * links ending in one, gets that target created, with the folders it needs; outside [WriteMode.InPlace] it is created
 * by rename too. A link another user left in a sticky folder everyone may write, such as `/tmp`, is never followed
 * unless that user owns the folder: it is [FileError.Inaccessible] with [SystemCause.Denied]. To write below
 * a folder of your app, where a link must never be written through, use a [Writer].
 *
 * @param ownerOnly leaves the file readable and writable by its owner alone, `600`, before any content goes in,
 *   instead of what the umask gives a new file or the permissions an existing one had. A rename's temp file is made
 *   `600`, and an in-place write narrows the file, and makes its backup `600`, before emptying it. Written in place,
 *   a file this user does not own is [FileError.WriteFailed], unless the process may change the mode of any file, as
 *   root may, which narrows it too. Each missing folder the write makes on the way is `700`, as [createDirectories]
 *   makes them with `ownerOnly`. It applies on Linux, Apple, Android and the JVM on a file system with POSIX
 *   permissions, and Windows ignores it.
 * @param executable gives the file an execute bit for each class that may read it, at the moment [ownerOnly] sets its
 *   mode, before any content goes in: a new file is `755` under umask `022`, and `700` with [ownerOnly]. A write by
 *   rename gives them to the new file before it takes the name. An in-place write adds them to the file itself, so
 *   every hard link sees them, and a file this user does not own is then [FileError.WriteFailed], unless the
 *   process may change the mode of any file, as root may. False leaves the mode alone, so an existing script stays
 *   executable. A write by rename gives its new file the mode of the file it replaces, setuid and setgid left out, and
 *   a write in place clears them before any content goes in. Where it applies is as for [ownerOnly].
 * @param modifiedAt gives the file this modification time, as finely as the platform keeps it: a write by rename sets
 *   it on the new file before it takes the name, and an in-place write once the content is written. Null leaves the
 *   time the write gives it. A time the file system cannot keep, such as one before 1901 on ext4, 1677 on APFS or
 *   1980 on FAT, fails the write with [FileError.WriteFailed], an in-place write undone.
 * @param unchangedSince refuses the write when the file is no longer the one this [stamp] describes, so a write of
 *   text read from the file does not replace what another process wrote since. It is compared before the write looks
 *   for a backup beside the file, and again right before a rename puts the new file in place or an in-place write
 *   empties the file, after its backup is made. Null writes whatever the file holds.
 * @return the [Written] way, [WriteWay.Renamed] or [WriteWay.InPlace], with the info of the file written;
 *   [FileError.ChangedSince] when the file changed since [unchangedSince], and [FileError.PendingBackup] when a backup
 *   of the file waits beside it, each with nothing written. A missing parent folder that could not be made is
 *   [FileError.WriteFailed] naming this path, with the folder as its [FailedAt.Folder]. Any other failure making the
 *   folders is what [createDirectories] answers.
 */
public fun Path.writeText(
    text: String,
    mode: WriteMode = WriteMode.Auto,
    ownerOnly: Boolean = false,
    executable: Boolean = false,
    modifiedAt: Instant? = null,
    unchangedSince: FileStamp? = null,
): Result<Written, FileError.WriteFileError> =
    writeBytes(text.encodeUtf8(), mode, ownerOnly, executable, modifiedAt, unchangedSince)

/** [writeText] for raw bytes, with the same answer. */
public fun Path.writeBytes(
    bytes: ByteArray,
    mode: WriteMode = WriteMode.Auto,
    ownerOnly: Boolean = false,
    executable: Boolean = false,
    modifiedAt: Instant? = null,
    unchangedSince: FileStamp? = null,
): Result<Written, FileError.WriteFileError> =
    write(mode, ownerOnly, executable = executable, modifiedAt = modifiedAt, unchangedSince = unchangedSince) {
        it.write(bytes)
    }

/**
 * Copies this file's content to [target], replacing what [target] held the way [writeBytes] would, with the same
 * [mode], rules and errors, and creating its missing parent folders. The content is streamed, so the file is never
 * held in memory whole.
 *
 * Only the content is copied unless [keepAttributes] says otherwise: an existing [target] keeps its own permissions,
 * as after any write, and a new one gets the permissions any new file gets, unless [ownerOnly] leaves it `600` either
 * way, as [writeText] describes. A [target] that is this very file, under another name, through a hard link or
 * through a symlink, is left as it is and the answer is [Copied.Unchanged].
 *
 * A link at [target] is followed, as a write follows it.
 *
 * ```kotlin
 * script.copyTo(backupDir / script.name, keepAttributes = true)   // still executable, same modification time
 *     .onError { println("not backed up: $it") }
 * ```
 *
 * @param keepAttributes gives [target] this file's permissions before any content goes in, and this file's
 *   modification time once the content is in, to the precision both file systems keep, so the copy reads as the same
 *   file to tools that compare the two.
 *   [ownerOnly] wins over the permissions: the copy is `600` whatever this file's mode. Windows keeps the time; of the
 *   permissions, Windows native carries only the read-only flag, as every write there does, set once the content is
 *   in since it would refuse the content, and the JVM there none.
 * @param executable adds an execute bit for each class that may read [target], as [writeText] describes, to whatever
 *   mode it gets otherwise: its own, the one [keepAttributes] carries over, or `600` with [ownerOnly].
 * @param modifiedAt gives [target] this modification time, as [writeText] sets it, in place of the one
 *   [keepAttributes] carries over. A time the file system cannot keep fails the copy with [FileError.WriteFailed].
 * @return how [target] was written, as [writeText] answers, or [Copied.Unchanged] for this file itself;
 *   [FileError.NotFound], [FileError.NotRegularFile] or [FileError.Inaccessible] naming this path when it is not a
 *   regular file this process may read, checked before [target] is touched; otherwise what writing [target] returns,
 *   where a read of this file that fails partway is the write's failure.
 */
public fun Path.copyTo(
    target: Path,
    mode: WriteMode = WriteMode.Auto,
    ownerOnly: Boolean = false,
    executable: Boolean = false,
    keepAttributes: Boolean = false,
    modifiedAt: Instant? = null,
): Result<Copied, FileError> {
    val found = when (val looked = metadata()) {
        is Result.Success -> looked.value
        is Result.Error -> return looked
    }
    if (found.type != FileType.Regular) return Err(FileError.NotRegularFile(this, typeOf(found)))
    target.refusedPath()?.let { return it }
    // Writing would empty the very file being read.
    if (isSameFile(this, target.namedEntry())) return info().map { Copied.Unchanged(it) }
    val kept = if (keepAttributes) {
        when (val read = keptAttributes()) {
            is Result.Success -> read.value
            is Result.Error -> return read
        }
    } else {
        null
    }
    val source = when (val opened = openSource()) {
        is Result.Success -> opened.value
        is Result.Error -> return opened
    }
    return target.writeFrom(source, mode, ownerOnly, kept, executable, modifiedAt)
}

/** What [copyTo] carries onto the file it writes: the source's [permissions], where it has them, and [modified]. */
internal class KeptAttributes(
    val permissions: Int?,
    val modified: Instant,
)

/** The modification time a write gives its file: [modifiedAt] when asked for, else the one [kept] from a source. */
internal fun modifiedTimeFor(
    modifiedAt: Instant?,
    kept: KeptAttributes?,
): Instant? = modifiedAt ?: kept?.modified

internal fun Path.keptAttributes(): Result<KeptAttributes, FileError> = try {
    Ok(KeptAttributes(permissionBits(this), fileInfoAt(this).modifiedAt))
} catch (e: Exception) {
    inaccessibleUnlessGone(e)
}

/** What a copy keeps of this open file, read at [path], from the open file itself. */
internal fun FileSource.keptAttributes(path: Path): Result<KeptAttributes, FileError> = try {
    val info = info()
    // Windows tells no permissions of an open file.
    Ok(KeptAttributes(info.permissions?.bits ?: permissionBits(path), info.modifiedAt))
} catch (e: Exception) {
    path.inaccessibleUnlessGone(e)
}

/** This file opened for reading, or with [streams] the FIFO or character device too, as [openFileSource] opens it. */
internal fun Path.openSource(streams: Boolean = false): Result<FileSource, FileError.ReadFileError> {
    // Not left to the open: Node on Windows drops the separator, and would open the file.
    if (hasTrailingSeparator) readableMetadata(streams).onError { return Err(it) }
    return try {
        Ok(openFileSource(this, streams = streams))
    } catch (e: NotRegularFileFailure) {
        Err(FileError.NotRegularFile(this, e.type))
    } catch (e: Exception) {
        inaccessibleUnlessGone(e)
    }
}

/** Replaces this file's content with everything [source] holds, as [writeBytes] would, and closes [source]. */
internal fun Path.writeFrom(
    source: RawSource,
    mode: WriteMode,
    ownerOnly: Boolean = false,
    kept: KeptAttributes? = null,
    executable: Boolean = false,
    modifiedAt: Instant? = null,
): Result<Written, FileError> = try {
    write(mode, ownerOnly, kept = kept, executable = executable, modifiedAt = modifiedAt) { it.transferFrom(source) }
} finally {
    source.closeQuietly()
}

/**
 * Replaces this file's content with what [content] puts into the sink it is handed, as [writeText] describes.
 * [content] runs at most once. [keepGroup] hands a renamed copy the file's group, as [copyGroup] does,
 * [carryAttributes] its ACL and extended attributes, as [copyAttributes] does, and [backUp], when set, makes an
 * in-place write's backup in place of [WriteFolder.copyFile]. With [kept], the file gets those
 * permissions before any content and that modification time after it, as [copyTo] describes; without, [modifiedAt].
 * [unchangedSince] refuses a file changed since, as [writeText] describes. [owners] says whose
 * link one at this path is.
 */
internal fun Path.write(
    mode: WriteMode,
    ownerOnly: Boolean = false,
    keepGroup: (from: Path, to: Path) -> Boolean = ::copyGroup,
    carryAttributes: (from: Path, to: Path) -> Boolean = ::copyAttributes,
    kept: KeptAttributes? = null,
    backUp: ((from: Path, to: Path, ownerOnly: Boolean) -> HeldFile)? = null,
    executable: Boolean = false,
    modifiedAt: Instant? = null,
    unchangedSince: FileStamp? = null,
    owners: LinkOwners? = systemLinkOwners,
    content: (Sink) -> Unit,
): Result<Written, FileError.WriteFileError> = beginWrite(
    mode,
    ownerOnly,
    keepGroup,
    carryAttributes,
    kept,
    backUp,
    executable,
    modifiedAt,
    unchangedSince,
    owners,
).flatMap { it.put(content) }

/** Begins the write [write] describes, for its content to be put in and the write finished; why it could not begin. */
internal fun Path.beginWrite(
    mode: WriteMode,
    ownerOnly: Boolean = false,
    keepGroup: (from: Path, to: Path) -> Boolean = ::copyGroup,
    carryAttributes: (from: Path, to: Path) -> Boolean = ::copyAttributes,
    kept: KeptAttributes? = null,
    backUp: ((from: Path, to: Path, ownerOnly: Boolean) -> HeldFile)? = null,
    executable: Boolean = false,
    modifiedAt: Instant? = null,
    unchangedSince: FileStamp? = null,
    owners: LinkOwners? = systemLinkOwners,
): Result<OpenWrite, FileError.WriteFileError> {
    refusedPath()?.let { return it }
    if (endsInDotName()) return Err(folderWriteError(namedEntry()))
    (val target = path, val followLinks) = writeTarget(owners).getOrElse { return Err(it) }
    val looked = metadata()
    if (hasTrailingSeparator && looked is Result.Error) return looked
    if (looked is Result.Error && looked.error !is FileError.NotFound) {
        // The folders' own failure comes first, since it names the level that refused.
        val created = createFoldersFor(target, ownerOnly)
        return if (created is Result.Error) created else looked
    }
    val existing = (looked as? Result.Success)?.value
    if (existing != null && existing.type != FileType.Regular) {
        return Err(FileError.NotRegularFile(this, typeOf(existing)))
    }
    val existed = existing != null
    val identityDecides = mode == WriteMode.Atomic || mode == WriteMode.Auto && renameReplacesAtomically
    val identity = if (existed && identityDecides) fileIdentity(target) else null
    val way = replacementFor(mode, target, existed, identity)
    // Asked before any folder or file is made, so a name that cannot be written leaves nothing behind.
    sidecarTooLong(target, way, existed)?.let { return it }
    if (target.changedSince(unchangedSince)) return Err(FileError.ChangedSince(this))
    val folder = PathFolder(target.folderOrNull(), keepGroup, backUp, followLinks)
    folder.pendingBackup(target.nameOrEmpty(), this) { linkToCopies() }?.let { return Err(it) }
    val created = createFoldersFor(target, ownerOnly)
    if (created is Result.Error) return created
    val plan = WritePlan(
        path = this,
        folder = folder,
        name = target.nameOrEmpty(),
        mode = mode,
        ownerOnly = ownerOnly,
        keptPermissions = kept?.permissions,
        executable = executable,
        modified = modifiedTimeFor(modifiedAt, kept),
        carryAttributes = carryAttributes,
        unchangedSince = unchangedSince,
    )
    val begun = when (way) {
        Replacement.Rename -> plan.beginByRename(existed)
        Replacement.InPlace -> plan.beginInPlace(existed)
        is Replacement.Refused -> return Err(FileError.AtomicRefused(this, way.why))
    }
    return if (begun is Result.Error && !followLinks) Err(whyNotBegun(begun.error, owners)) else begun
}

/**
 * Why a write of this path that followed no link could not begin, where all that is known is that it [failed]: an open
 * that met a link put there since only says that there was one, not that it was another user's.
 */
internal fun Path.whyNotBegun(
    failed: FileError.WriteFileError,
    owners: LinkOwners?,
): FileError.WriteFileError {
    // It alone tells where the backup is.
    if (failed is FileError.RestoreFailed) return failed
    writeTarget(owners).onError { return it }
    if (failed !is FileError.WriteFailed || !failed.exception.isReplacedMeanwhile()) return failed
    return FileError.WriteFailed(this, SystemCause.Other, ReplacedMeanwhile(this, being = "written"), failed.at)
}

/**
 * Whether the file at this path is no longer the one [stamp] describes, a file that cannot be looked up included;
 * false without a stamp.
 */
private fun Path.changedSince(stamp: FileStamp?): Boolean {
    if (stamp == null) return false
    val now = try {
        stampAt(this)
    } catch (_: Exception) {
        null
    }
    return now != stamp
}

/**
 * Why a write of this path, which names the folder [entry] by a trailing `.` or `..`, is refused:
 * [FileError.NotRegularFile] when a folder is there, [FileError.NotADirectory] naming [entry] when something else is,
 * [FileError.NotFound] when nothing is, or the error looking it up.
 */
internal fun Path.folderWriteError(entry: Path): FileError.WriteFileError = when (val looked = entry.metadata()) {
    is Result.Success -> when {
        looked.value.type == FileType.Directory -> FileError.NotRegularFile(this, FileType.Directory)
        else -> FileError.NotADirectory(entry, entry.typeOf(looked.value))
    }
    is Result.Error -> when (looked.error) {
        is FileError.NotFound -> FileError.NotFound(this)
        else -> looked.error
    }
}

/**
 * Creates the missing folders [target], the file a write of this path lands in, passes through. A level that could not
 * be made is a [FileError.WriteFailed] naming this path, with that level as its [FailedAt.Folder]; any other error
 * is what [createDirectories] answers.
 */
private fun Path.createFoldersFor(
    target: Path,
    ownerOnly: Boolean,
): EmptyResult<FileError.WriteFileError> {
    val created = makeFolders(target.folderOrNull() ?: return Ok(Unit), pathFolderMode(ownerOnly))
    val failed = (created as? Result.Error)?.error as? FileError.WriteFailed ?: return created
    return Err(failed.copy(path = this, at = FailedAt.Folder(failed.path)))
}

/**
 * [FileError.NameTooLong] for a write of this path that replaces [target] the [way] given, when the partial backup an
 * in-place write of a file that [existed] makes beside [target] has a name longer than a file system takes. Null when
 * it fits, or when the write makes none; a rename's temp always fits, as [tempBeside] names it.
 */
private fun Path.sidecarTooLong(
    target: Path,
    way: Replacement,
    existed: Boolean,
): Err<FileError.NameTooLong>? {
    if (way != Replacement.InPlace || !existed) return null
    return partialBackupTooLong(target)
}

/** How one write replaces its target, decided from its [WriteMode] and what is at the target. */
private sealed interface Replacement {
    data object Rename : Replacement

    data object InPlace : Replacement

    data class Refused(val why: AtomicRefusal) : Replacement
}

// A target that is still a symlink is one this platform cannot follow, and a rename would put a regular file in
// the link's place.
private fun replacementFor(
    mode: WriteMode,
    target: Path,
    existed: Boolean,
    identity: FileIdentity?,
): Replacement = when (mode) {
    WriteMode.InPlace -> Replacement.InPlace
    WriteMode.Auto -> when {
        isSymlink(target) -> Replacement.InPlace
        !existed -> Replacement.Rename
        renameReplacesAtomically && identity?.ownedByCurrentUser == true && whyRenameLoses(identity) == null ->
            Replacement.Rename
        else -> Replacement.InPlace
    }
    WriteMode.Atomic -> when {
        isSymlink(target) -> Replacement.Refused(AtomicRefusal.Symlink)
        !existed -> Replacement.Rename
        else -> identity?.let(::whyRenameLoses)?.let { Replacement.Refused(it) } ?: Replacement.Rename
    }
    WriteMode.Replace -> if (isSymlink(target)) Replacement.InPlace else Replacement.Rename
}

/**
 * What replacing a file of this [identity] by a renamed copy would lose, or null when nothing known: an owner the
 * platform does not say refuses nothing, other links refuse whoever owns it.
 */
internal fun whyRenameLoses(identity: FileIdentity): AtomicRefusal? = when {
    identity.hasOtherLinks -> AtomicRefusal.OtherHardLinks
    identity.ownedByCurrentUser == false -> AtomicRefusal.OtherOwner
    else -> null
}

/**
 * One write of [path] into the file [name] in [folder], the file it lands in, as a write worked it out: the
 * [permissions] and [modified] time the file gets, where it has them, whether it is made [executable], whether it, its
 * temp and backup are made for the owner alone, [ownerOnly], and which [mode] decides a group that cannot be kept.
 * The file gets [givenPermissions] when asked for, else `600` with [ownerOnly], else [keptPermissions]; a new file
 * without any asks for [newFileMode], which the umask narrows. With [unchangedSince], a file changed since is refused
 * right before the rename or the emptying. An in-place write is undone only while [canUndo] says [folder] is still the
 * folder it began in.
 */
internal class WritePlan(
    val path: Path,
    val folder: WriteFolder,
    val name: OsString,
    val mode: WriteMode,
    val ownerOnly: Boolean,
    keptPermissions: Int?,
    val executable: Boolean,
    val modified: Instant?,
    val newFileMode: Int = NEW_FILE_MODE,
    val carryAttributes: (from: Path, to: Path) -> Boolean = ::copyAttributes,
    val unchangedSince: FileStamp? = null,
    val canUndo: () -> Boolean = { true },
    givenPermissions: Int? = null,
) {
    val permissions: Int? = givenPermissions ?: ownerOnlyFileMode(ownerOnly) ?: keptPermissions

    // A write clears these for a writer without CAP_FSETID, so the ones asked for are set again once it is written.
    private val setIdGiven: Int? = permissions?.and(SET_ID_BITS)?.takeIf { it != 0 }

    private val target: Path = folder.pathOf(name)

    /**
     * Makes the temp a rename write fills, with the file's group, permissions and attributes, or begins the in-place
     * write [mode] falls back to when those cannot be kept; why neither could begin otherwise, with nothing left.
     */
    fun beginByRename(existed: Boolean): Result<OpenWrite, FileError.WriteFileError> {
        var temp = target.tempBeside()
        var made: HeldFile? = null
        val lost = try {
            if (existed) {
                // A rename never opens the file, so without this it would replace one this process may not touch.
                failingAt(FailedAt.LinkTarget(target)) {
                    folder.openSource(name).close()
                    folder.checkWritable(name)
                }
            }
            // Empty until it has the file's group and permissions.
            (val madeAt = path, val copy = file) = failingAt(FailedAt.Temp(temp)) { createTemp(temp) }
            temp = madeAt
            made = copy
            keptOnto(copy, temp, existed) ?: return Ok(failingAt(FailedAt.Temp(temp)) { RenameWrite(copy, temp) })
        } catch (e: Exception) {
            made?.closeQuietly()
            folder.deleteQuietly(temp.nameOrEmpty())
            return Err(e.writeError(path))
        }
        val copy = checkNotNull(made)
        copy.closeQuietly()
        folder.deleteQuietly(temp.nameOrEmpty())
        if (mode == WriteMode.Atomic) return Err(FileError.AtomicRefused(path, lost))
        path.partialBackupTooLong(target)?.let { return it }
        return beginInPlace(existed = true)
    }

    /**
     * Creates the temp [named], or the short `.<id>.tmp` beside the file when the file system refuses [named] as too
     * long, as one that takes fewer bytes in a name than 255 does: where it was made, and the file held open there.
     */
    private fun createTemp(named: Path): HeldTemp = try {
        HeldTemp(named, folder.createHeldFile(named.nameOrEmpty(), ownerOnlyFileMode(ownerOnly), newFileMode))
    } catch (e: Exception) {
        val short = target.unnamedTempBeside(newWriteId())
        val shorter = short.nameOrEmpty().byteSize() < named.nameOrEmpty().byteSize()
        if (e.ioCause() != SystemCause.NameTooLong || !shorter) throw e
        HeldTemp(short, folder.createHeldFile(short.nameOrEmpty(), ownerOnlyFileMode(ownerOnly), newFileMode))
    }

    /**
     * Gives [copy], the new temp at [temp], the group, permissions, attributes and execute bits the file gets, and
     * answers what it could not keep of a file that [existed], unless [mode] replaces it anyway; null when nothing.
     */
    private fun keptOnto(
        copy: HeldFile,
        temp: Path,
        existed: Boolean,
    ): AtomicRefusal? {
        val groupKept = !existed || folder.copyGroup(name, temp.nameOrEmpty())
        var lost = if (groupKept) null else AtomicRefusal.GroupNotKept
        if (lost == null || mode == WriteMode.Replace) {
            // After the group, since a chown can clear the setuid and setgid bits. A group that was not kept
            // gets none of the file's group permissions, which were meant for the group the copy does not have.
            val keep = if (groupKept) PERMISSION_BITS else PERMISSION_BITS and GROUP_BITS.inv()
            when {
                permissions != null -> copy.setPermissions(permissions and keep)
                existed -> folder.permissionBits(name)?.let { copy.setPermissions(it and keep and SET_ID_BITS.inv()) }
            }
            // After the permissions, which would set an ACL's mask, and before the execute bits added to it.
            if (existed && !carryAttributes(target, folder.pathOf(temp.nameOrEmpty()))) {
                lost = lost ?: AtomicRefusal.Attributes
            }
        }
        if (lost != null && mode != WriteMode.Replace) return lost
        if (executable) {
            copy.permissionBits()?.let { copy.setPermissions(it.withExecuteForReaders()) }
        }
        return null
    }

    /**
     * Backs the file up, when it [existed], and opens it emptied for an in-place write; why it could not begin
     * otherwise, with the file as it was.
     */
    fun beginInPlace(existed: Boolean): Result<OpenWrite, FileError.WriteFileError> {
        var partPath: Path? = null
        var backupPath: Path? = null
        var backup: HeldFile? = null
        val sink = try {
            if (existed) {
                val id = newWriteId()
                partPath = target.besideWith(PARTIAL_BACKUP_SUFFIX, id)
                // The mode of a file with an ACL holds its mask, which can let the group into a copy it may not read.
                val forOwnerAlone = ownerOnly || fileIdentity(target)?.carriesAttributes == true
                backup = failingAt(FailedAt.Backup(partPath)) {
                    try {
                        folder.backUp(name, partPath.nameOrEmpty(), forOwnerAlone)
                    } catch (e: Exception) {
                        // A file system may take fewer bytes in a name than the 255 the backup's name was checked for.
                        if (e.ioCause() != SystemCause.NameTooLong) throw e
                        val bytes = partPath.nameOrEmpty().byteSize()
                        return Err(FileError.NameTooLong(path, LongName.PartialBackup, bytes))
                    }
                }
                // Only a backup holding all the file had is ever named as one, so a crash during the copy cannot pass
                // for a backup worth restoring.
                backupPath = target.besideWith(BACKUP_SUFFIX, id)
                failingAt(FailedAt.Backup(partPath)) { backup.moveTo(backupPath) }
            }
            if (target.changedSince(unchangedSince)) {
                null
            } else {
                // Opening empties the file, so an open that fails has changed nothing and needs no restore.
                failingAt(FailedAt.LinkTarget(target)) {
                    folder.openSink(name, append = false, inPlaceMode(existed), newFileMode)
                }
            }
        } catch (e: Exception) {
            backup?.closeQuietly()
            partPath?.let { folder.deleteQuietly(it.nameOrEmpty()) }
            backupPath?.let { folder.deleteQuietly(it.nameOrEmpty()) }
            return Err(e.writeError(path))
        }
        if (sink == null) {
            backup?.closeQuietly()
            backupPath?.let { folder.deleteQuietly(it.nameOrEmpty()) }
            return Err(FileError.ChangedSince(path))
        }
        val open = InPlaceWrite(sink, backup, backupPath)
        if (existed && permissions == null && !executable) sink.dropSetIdBits()
        try {
            // A new file has the mode the umask gave it only once it is made.
            if (executable && permissions == null && !existed) {
                failingAt(FailedAt.LinkTarget(target)) {
                    val made = sink.permissionBits()
                    if (made != null) sink.setPermissions(made.withExecuteForReaders())
                }
            }
        } catch (e: Exception) {
            return Err(open.fail(e))
        }
        return Ok(open)
    }

    /**
     * The mode an in-place write gives the file before emptying it, so a file this user may not change the mode of is
     * refused as it was; null to leave it as it is, or as the umask makes a new one.
     */
    private fun inPlaceMode(existed: Boolean): Int? {
        if (!executable) return permissions
        val base = permissions ?: if (existed) folder.permissionBits(name)?.and(SET_ID_BITS.inv()) else null
        return base?.withExecuteForReaders()
    }

    /**
     * Clears the setuid and setgid bits of the file an in-place write empties, as Linux clears them on a write by a
     * process without the privilege to keep them. A process that may not change the mode is such a process, so a
     * refusal leaves that to the write.
     */
    private fun FileSink.dropSetIdBits() {
        try {
            val bits = permissionBits() ?: return
            if (bits and SET_ID_BITS != 0) setPermissions(bits and SET_ID_BITS.inv())
        } catch (_: Exception) {
            // The write that follows clears them for a process that may not.
        }
    }

    /** Sets [setIdGiven] again once the content is in, read back through [bits] and set through [set]. */
    private inline fun restoreSetIdGiven(
        bits: () -> Int?,
        set: (Int) -> Unit,
    ) {
        val given = setIdGiven ?: return
        bits()?.let { set(it or given) }
    }

    /** A write filling [copy], the held temp at [temp], renamed over the file once finished. */
    private inner class RenameWrite(
        private val copy: HeldFile,
        private val temp: Path,
    ) : OpenWrite(path, FailedAt.Temp(temp)) {
        override val sink: Sink = copy.sink().buffered()

        override fun placed(): Result<Written, FileError.WriteFileError> {
            var written: FileInfo? = null
            var changed = false
            var inPlace: Result<Written, FileError.WriteFileError>? = null
            var tempLeft = false
            val failure = try {
                copy.use {
                    failingAt(at) { sink.close() }
                    failingAt(FailedAt.Temp(temp)) {
                        restoreSetIdGiven(copy::permissionBits, copy::setPermissions)
                    }
                    modified?.let { setKeptModifiedTime(temp, it, copy::setModifiedTime) { copy.info().modifiedAt } }
                    failingAt(FailedAt.Temp(temp)) {
                        copy.sync()
                        copy.keepForReading()
                    }
                    changed = target.changedSince(unchangedSince)
                    if (!changed) {
                        if (failingAt(FailedAt.Temp(temp)) { movedUnlessBusy() }) {
                            // Read after the rename, which moves the file's changedAt on most file systems.
                            written = failingAt(FailedAt.LinkTarget(target)) { copy.info() }
                        } else {
                            // The temp goes first, so nothing is left beside the file whatever the write in place does.
                            tempLeft = !folder.deletedQuietly(temp.nameOrEmpty())
                            inPlace = writtenInPlaceFrom(copy)
                        }
                    }
                }
                null
            } catch (e: Exception) {
                e
            }
            // A host that refuses to delete a file still open, as wasmtime on Windows does, lets it go once closed.
            if (tempLeft) folder.deleteQuietly(temp.nameOrEmpty())
            inPlace?.let { return it }
            if (failure != null || changed) {
                folder.deleteQuietly(temp.nameOrEmpty())
                return Err(failure?.writeError(path) ?: FileError.ChangedSince(path))
            }
            // The content is in place once renamed, so a folder that will not sync costs durability, not the write.
            val _ = folder.sync()
            return Ok(Written(WriteWay.Renamed, checkNotNull(written)))
        }

        /**
         * Renames [copy] over the file, or answers false where [WriteMode.Auto] may write in place instead because the
         * system refused the rename as busy, as Linux refuses one over a mount point such as a bind-mounted file.
         */
        private fun movedUnlessBusy(): Boolean = try {
            copy.moveTo(target)
            true
        } catch (e: Exception) {
            if (mode != WriteMode.Auto || e.ioCause() != SystemCause.Busy) throw e
            false
        }

        /** Writes what [copy] holds into the file in place, as [WriteMode.Auto] does when a rename cannot keep it. */
        private fun writtenInPlaceFrom(copy: HeldFile): Result<Written, FileError.WriteFileError> {
            path.partialBackupTooLong(target)?.let { return it }
            return beginInPlace(existed = true).flatMap { open ->
                open.put { sink ->
                    val _ = sink.transferFrom(copy.source())
                }
            }
        }

        override fun failed(cause: Exception): FileError.WriteFileError {
            // A rename write restores nothing, so abandoning it never fails.
            val _ = abandoned()
            return cause.writeError(path)
        }

        override fun abandoned(): FileError.RestoreFailed? {
            sink.closeQuietly()
            copy.closeQuietly()
            folder.deleteQuietly(temp.nameOrEmpty())
            return null
        }

        override fun released() = copy.closeQuietly()
    }

    /**
     * A write into [file] itself, opened emptied, with the [backup] held open at [backupPath] to restore from when the
     * file was there before.
     */
    private inner class InPlaceWrite(
        private val file: FileSink,
        private val backup: HeldFile?,
        private val backupPath: Path?,
    ) : OpenWrite(path, FailedAt.LinkTarget(target)) {
        override val sink: Sink = file.buffered()

        override fun placed(): Result<Written, FileError.WriteFileError> {
            val written = try {
                sink.use {
                    // Every byte is in before the time is set and the file read, so nothing written later moves either.
                    failingAt(at) { it.flush() }
                    failingAt(FailedAt.LinkTarget(target)) {
                        restoreSetIdGiven(file::permissionBits, file::setPermissions)
                    }
                    if (modified != null) {
                        setKeptModifiedTime(target, modified, file::setModifiedTime) { file.info().modifiedAt }
                    }
                    failingAt(FailedAt.LinkTarget(target)) { file.info() }
                }
            } catch (e: Exception) {
                return Err(failed(e))
            }
            backup?.closeQuietly()
            backupPath?.let { folder.deleteQuietly(it.nameOrEmpty()) }
            return Ok(Written(WriteWay.InPlace, written))
        }

        override fun failed(cause: Exception): FileError.WriteFileError = abandoned() ?: cause.writeError(path)

        override fun abandoned(): FileError.RestoreFailed? {
            val undone = undo() ?: return null
            // Only a backup proved gone goes unnamed: pointing a recovery at a path that holds nothing is worse than
            // saying there is none, and a lookup that cannot answer has proved nothing.
            return restoreFailed(path, undone, backup = backupPath?.takeUnless { folder.isGone(it.nameOrEmpty()) })
        }

        override fun released() {
            file.closeQuietly()
            backup?.closeQuietly()
        }

        /** Puts the file back as it was, or removes a new one, as [undoFailure] does; why that failed, or null. */
        private fun undo(): Exception? {
            sink.closeQuietly()
            // Reached by path, a replaced folder's undo would land on whatever has its name by now.
            if (!canUndo()) {
                backup?.closeQuietly()
                return null
            }
            val undo = if (backupPath != null && backup != null) Undo.Restore(backupPath, backup) else Undo.Remove
            val undone = undoFailure(undo, folder, name)
            backup?.closeQuietly()
            return undone
        }
    }
}

/**
 * A write begun on the file at [path] and not yet ended: [sink] takes its content, and [finish] places it, [fail]
 * undoes it for a failure, or [abandon] undoes it without one. Each ends it, and [abandon] after the end does nothing.
 * A failure writing into [sink] is one at [at], the temp of a rename or the file itself in place.
 */
@PublishedApi
internal abstract class OpenWrite(
    val path: Path,
    val at: FailedAt,
) {
    internal abstract val sink: Sink

    private var ended = false

    /** Places what [sink] took: renamed over the file, or left in it with its backup removed. */
    protected abstract fun placed(): Result<Written, FileError.WriteFileError>

    /** Undoes the write and answers [cause] as the write's failure. */
    protected abstract fun failed(cause: Exception): FileError.WriteFileError

    /** Undoes the write, the temp removed or the file put back as it was; why it could not be put back, or null. */
    protected abstract fun abandoned(): FileError.RestoreFailed?

    /** Closes what the write holds open, unflushed, and leaves every file as it is, as a killed process would. */
    protected abstract fun released()

    fun finish(): Result<Written, FileError.WriteFileError> {
        ended = true
        return placed()
    }

    fun fail(cause: Exception): FileError.WriteFileError {
        ended = true
        return failed(cause)
    }

    fun abandon(): FileError.RestoreFailed? {
        if (ended) return null
        ended = true
        return abandoned()
    }

    /**
     * Puts what [content] writes into [sink] and finishes, or undoes it all when [content] fails. A Throwable that is
     * no Exception goes on as thrown and stops the write as a killed process would: the files stay, nothing stays open.
     */
    fun put(content: (Sink) -> Unit): Result<Written, FileError.WriteFileError> {
        var killed = true
        try {
            content(sink)
            sink.flush()
            killed = false
        } catch (e: Exception) {
            killed = false
            return Err(fail(e))
        } finally {
            if (killed) {
                ended = true
                released()
            }
        }
        return finish()
    }
}

/**
 * Removes this file, symlink or empty directory. A symlink goes as a link, so what it points at stays, also
 * when that is missing. A directory that still holds entries is [FileError.WriteFailed]; [deleteRecursively]
 * clears a tree. A path whose last name is `.` or `..`, such as `dir / "sub" / ".."`, is [FileError.InvalidName] with
 * [NameProblem.DotName], as POSIX `rmdir` refuses it, and nothing is removed. A trailing separator names a folder, so
 * a file or a link to one named so, such as `notes.txt/`, is [FileError.NotFound], and a link to a folder is
 * [FileError.WriteFailed] with the cause [SystemCause.NotFound]; each stays.
 * Under WASI on a Windows host, no program, this one included, can delete a file kern holds open, such as an
 * [AppendFile] or a file being read, until it is closed: that is [FileError.WriteFailed] with the cause
 * [SystemCause.Denied].
 *
 * @return `Ok` once the entry is gone; [FileError.NotFound] when nothing is there; [FileError.WriteFailed] when it
 *   could not be removed.
 */
public fun Path.delete(): EmptyResult<FileError> = deleteWith(SystemRemovals)

/** [delete] through [calls]. */
internal fun Path.deleteWith(calls: RemovalCalls): EmptyResult<FileError> {
    refusedForRemoval()?.let { return it }
    if (hasTrailingSeparator) {
        // Settled before any removal: Node on Windows drops the separator, and would remove the file or the link.
        metadata(calls::probe).onError { return Err(it) }
        if (calls.isLink(withoutTrailingSeparator())) {
            return Err(FileError.WriteFailed(this, SystemCause.NotFound, null))
        }
        return deleteEntry(calls)
    }
    // A link is removed as itself, never the folder it may point at, and one whose target is missing is still there.
    return if (calls.isLink(this)) {
        calls.deleteLink(this)?.let { Err(writeFailed(this, it)) } ?: Ok(Unit)
    } else {
        deleteEntry(calls)
    }
}

/** The calls a removal makes by path, which a test replaces with ones that answer as another system does. */
internal interface RemovalCalls {
    /** What is at [path], as [probePath] looks it up. */
    fun probe(path: Path): PathProbe

    /** Whether [path] is itself a link, as [isSymlink] answers. */
    fun isLink(path: Path): Boolean

    /** Removes the link at [path], as the common [deleteLink] does. */
    fun deleteLink(path: Path): Exception?

    /** Removes the file or empty folder at [path], as [FileCalls.delete] does, throwing why it could not. */
    fun delete(path: Path)
}

/** The removal calls of the system itself. */
internal object SystemRemovals : RemovalCalls {
    override fun probe(path: Path): PathProbe = probePath(path)

    override fun isLink(path: Path): Boolean = isSymlink(path)

    override fun deleteLink(path: Path): Exception? = com.fromwau.kern.fs.deleteLink(path)

    override fun delete(path: Path) = fileCalls.delete(path, mustExist = true)
}

/** Why this path may not be removed or moved: [refusedPath]'s answer, or a last name of `.` or `..`. */
private fun Path.refusedForRemoval(): Err<FileError>? {
    refusedPath()?.let { return it }
    return if (endsInDotName()) Err(FileError.InvalidName(this, NameProblem.DotName)) else null
}

private fun Path.deleteEntry(calls: RemovalCalls): EmptyResult<FileError> = try {
    calls.delete(this)
    Ok(Unit)
} catch (e: Exception) {
    metadata(calls::probe).fold(
        // It is there, so the removal itself is what failed: a directory with entries, or a read-only parent.
        onSuccess = { Err(writeFailed(this, e)) },
        onError = { Err(it) },
    )
}

/**
 * Makes the one folder [path] in its existing parent with the permission bits [mode], which the umask narrows, where
 * the platform has permissions. True once made, and false when a folder, or a link to one, is already at [path];
 * throws what the platform said when it could not be made, also when anything else is already there.
 */
internal fun makeFolder(
    path: Path,
    mode: Int,
): Boolean = createFolder(path, mode).madeOrThere { isFolderAt(path) }

/** Whether a folder was made, or why not. */
internal sealed interface FolderMade {
    data object Made : FolderMade

    /** Making it failed for [failure], built right after the call; [alreadyExists] when something has the name. */
    class Refused(val alreadyExists: Boolean, val failure: Exception) : FolderMade {
        /** Refused for [failure], whose cause tells whether something has the name. */
        constructor(failure: OsCallFailure) : this(failure.ioCause == SystemCause.AlreadyExists, failure)
    }
}

/** True once made, false when [isFolder] finds a folder already there, and the failure thrown otherwise. */
internal inline fun FolderMade.madeOrThere(isFolder: () -> Boolean): Boolean = when (this) {
    FolderMade.Made -> true
    is FolderMade.Refused -> if (alreadyExists && isFolder()) false else throw failure
}

/** Makes the one folder [path] as [makeFolder] does, answering whether it was made. */
internal expect fun createFolder(
    path: Path,
    mode: Int,
): FolderMade

/** Whether a folder, or a link to one, is at [path] now, for [makeFolder] to tell one already there from a failure. */
internal fun isFolderAt(path: Path): Boolean = path.metadata().getOrNull()?.type == FileType.Directory

/**
 * Moves this file or folder to [target] in one step, so nothing ever sees it half moved, and the old path is
 * gone once this succeeds. A symlink moves as itself rather than as what it points at, also one whose target is
 * missing. The missing folders [target] passes through are created first, as [createDirectories] makes them, and a
 * failure there is what [createDirectories] returns.
 *
 * Both paths must be on one file system: a move across two is [FileError.WriteFailed], so [copyTo] and [delete]
 * instead. A file already at [target] is replaced. A link at [target] is replaced as a link. A file moved onto a
 * folder, empty or not, is [FileError.NotRegularFile] naming [target], as [copyTo] answers, and so is a link, even one
 * to a folder.
 * A folder replaces only an empty folder, and only where the OS allows it: one moved onto anything else is
 * [FileError.NotADirectory] naming [target] with what is there, [FileType.Symlink] for a link, whatever it leads to.
 * A [target] with a trailing separator names a folder, so a file or a link moved to it, where no folder is, is
 * [FileError.WriteFailed] with the cause [SystemCause.NotFound], as `rename` refuses it with `ENOTDIR`. Where [target]
 * cannot be looked up, that is the error, and for a level above it that is no folder what [createDirectories] answers.
 * A link to a folder moved as `link/` to where a folder could go, and a folder moved onto one named so, are
 * [FileError.WriteFailed] with the cause [SystemCause.NotFound] too. No folder is created in any of these cases.
 * Nothing at this path is [FileError.NotFound], answered before any folder is created; every other failure is
 * [FileError.WriteFailed] naming [target], since the source is evidently there, except on Windows native, where a
 * link to a folder at [target] that a failed move removed and could not make again is [FileError.RestoreFailed] naming
 * [target]. This path or [target] with `.` or `..`
 * as its last name is [FileError.InvalidName] with [NameProblem.DotName], as POSIX `rename` refuses it, and nothing is
 * moved or created.
 * Under WASI on a Windows host, no program, this one included, can move or replace a file kern holds open, such as
 * an [AppendFile] or a file being read, until it is closed: that is [FileError.WriteFailed] with the cause
 * [SystemCause.Denied].
 */
public fun Path.moveTo(target: Path): EmptyResult<FileError> = moveWith(target, fileCalls::move)

/** [moveTo], with what is no link moved by [move], which throws why it could not. */
internal fun Path.moveWith(
    target: Path,
    move: (from: Path, to: Path) -> Unit,
): EmptyResult<FileError> {
    refusedForRemoval()?.let { return it }
    target.refusedForRemoval()?.let { return it }
    val sourceIsLink = isLinkAsNamed()
    // A link moves as itself, never as the folder it may point at, and one whose target is missing is still there.
    val source = if (sourceIsLink) {
        null
    } else {
        when (val looked = metadata()) {
            is Result.Success -> looked.value
            is Result.Error -> return looked
        }
    }
    val moving = if (source == null) FileType.Symlink else typeOf(source)
    val there = if (target.isLinkAsNamed()) FileType.Symlink else target.fileType().getOrNull()
    moveRefusal(moving, there, target)?.let { return Err(it) }
    val sourceThroughLink = hasTrailingSeparator && isSymlink(withoutTrailingSeparator())
    if (sourceThroughLink) return Err(FileError.WriteFailed(target, SystemCause.NotFound, null))
    if (!target.mayTake(moving)) return Err(target.refusedAsFolderName())
    val created = target.folderOrNull()?.let { makeFolders(it) }
    if (created is Result.Error) return created
    if (sourceIsLink) return moveLink(this, target)?.let { Err(writeFailed(target, it)) } ?: Ok(Unit)
    return try {
        move(asRenamed(), target.asRenamed())
        Ok(Unit)
    } catch (e: Exception) {
        metadata().fold(
            onSuccess = { Err(writeFailed(target, e)) },
            onError = { Err(it) },
        )
    }
}

/**
 * This path as a rename is given it. POSIX refuses a file or a link put at a name ending in a separator since it was
 * looked at, so the separator stays there; Win32 may refuse it as an invalid name, and WASI does not tell its host.
 */
private fun Path.asRenamed(): Path =
    if (hostOs == HostOs.Windows || hostOs == HostOs.Other) withoutTrailingSeparator() else this

/**
 * Why nothing but a folder is put at this path, which ends in a separator: why it cannot be looked up, or the level
 * above it that is no folder, as making the folders on the way answers, though none is made here.
 */
internal fun Path.refusedAsFolderName(): FileError {
    val refused = metadata().errorOrNull()
    if (refused != null && refused !is FileError.NotFound) return refused
    val missing = folderOrNull()?.let { missingLevels(it).getOrElse { error -> return error } }.orEmpty()
    // mkdir refuses a link to nothing, and only the topmost missing level can be one.
    val dangling = missing.lastOrNull()?.takeIf { it.isLinkAsNamed() }
    if (dangling != null) return FileError.WriteFailed(dangling, SystemCause.AlreadyExists, null)
    return FileError.WriteFailed(this, SystemCause.NotFound, null)
}

/**
 * Whether a [moving] may be moved to this name: one ending in a separator names a folder, so it takes only a folder,
 * and only where nothing or a folder itself is, not a link to one.
 */
private fun Path.mayTake(moving: FileType): Boolean {
    if (!hasTrailingSeparator) return true
    if (moving != FileType.Directory) return false
    val there = withoutTrailingSeparator().fileType(followLinks = false).getOrNull()
    return there == null || there == FileType.Directory
}

/**
 * Why moving a [moving] onto [there], each as it is without following a link, so a link is [FileType.Symlink], is
 * refused, naming [destination]; null when it may go ahead, [there] null being nothing. A link at the destination is
 * replaced as a link, so only a real folder there refuses a file or a link, and a folder replaces only a folder.
 */
internal fun moveRefusal(
    moving: FileType,
    there: FileType?,
    destination: Path,
): FileError? = when {
    (moving == FileType.Regular || moving == FileType.Symlink) && there == FileType.Directory ->
        FileError.NotRegularFile(destination, FileType.Directory)
    moving == FileType.Directory && there != null && there != FileType.Directory ->
        FileError.NotADirectory(destination, there)
    else -> null
}

/**
 * Removes this path and, when it is a directory, everything under it, like `rm -rf`. Every entry goes as it is, so a
 * symlink is removed as a link and its target is untouched. On Linux, macOS, iOS and the JVM each folder is held open
 * while its entries are removed, so a folder swapped for a link meanwhile never leads the removal elsewhere, and a tree
 * deeper than the system's longest path is removed too. Whatever is already gone, this path included, counts as
 * removed, so a missing path is `Ok`. Any other failure stops the walk and is returned, which can leave part of the
 * tree behind: a folder with entries that may not be listed is [FileError.Inaccessible], and one holding a name this
 * runtime cannot list, as on wasmtime, is [FileError.UnlistableName]. A path whose last name is `.` or `..` is
 * [FileError.InvalidName] with [NameProblem.DotName], as POSIX `rm` refuses it, and nothing is removed. A link to a
 * folder named with a trailing separator, such as `link/`, is refused as [FileError.WriteFailed] with the cause
 * [SystemCause.NotFound], as [delete] refuses it, and nothing is removed.
 */
public fun Path.deleteRecursively(): EmptyResult<FileError> = deleteRecursivelyWith()

/** [deleteRecursively] through [calls], each folder held by [hold]. */
internal fun Path.deleteRecursivelyWith(
    calls: RemovalCalls = SystemRemovals,
    hold: (Path) -> HeldFolder = ::holdFolder,
): EmptyResult<FileError> {
    refusedForRemoval()?.let { return it }
    // Removing first keeps a symlink a link: the tree below is only entered for a directory that resists.
    val removed = deleteWith(calls)
    val refusal = removed.errorOrNull() ?: return removed
    if (refusal is FileError.NotFound) return Ok(Unit)
    // Only an entry that is there is entered: below links that go round, Windows calls the entry itself just missing.
    if (refusal !is FileError.WriteFailed) return removed
    val named = withoutTrailingSeparator()
    val held = try {
        // Opened with its trailing separator, a link swapped in for the folder would be followed.
        hold(named)
    } catch (_: LevelMoved) {
        // No folder, or a link now: nothing below is this path's to remove, and the removal's own failure stands.
        return if (named.isVacant()) Ok(Unit) else removed
    } catch (e: Exception) {
        return okIfGone(e)
    }
    held.use { folder -> folder.removeEntries(this) }.onError { return Err(it) }
    val emptied = deleteWith(calls)
    return if (emptied is Result.Error && emptied.error is FileError.NotFound) Ok(Unit) else emptied
}

/** `Ok` when [failure] at this path means it is gone, otherwise why it could not be reached. */
private fun Path.okIfGone(failure: Exception): EmptyResult<FileError> =
    inaccessibleUnlessGone(failure).orIfNotFound<Unit, FileError> { }

/** Removes every entry in this folder, which is at [at], by name in it, each folder below held the same way. */
private fun HeldFolder.removeEntries(at: Path): EmptyResult<FileError> {
    val names = try {
        list()
    } catch (e: Exception) {
        (listFailed(at, e) as? FileError.UnlistableName)?.let { return Err(it) }
        return at.okIfGone(e)
    }
    for (name in names.sorted()) {
        removeEntry(name, at.entry(name)).onError { return Err(it) }
    }
    return Ok(Unit)
}

/** Removes the entry [name], which is at [at], and everything below it when it is a folder. */
private fun HeldFolder.removeEntry(
    name: OsString,
    at: Path,
): EmptyResult<FileError> {
    if (removeOrFailure(name, folder = false) == null) return Ok(Unit)
    // An empty folder goes at once, also one that may not be listed.
    if (removeOrFailure(name, folder = true) == null) return Ok(Unit)
    val child = try {
        child(name)
    } catch (_: LevelMoved) {
        // A folder swapped for a file or a link since, which goes as itself, or one that refuses the removal.
        return removeOrFailure(name, folder = false)?.let { Err(writeFailed(at, it)) } ?: Ok(Unit)
    } catch (e: Exception) {
        return at.okIfGone(e)
    }
    child.use { it.removeEntries(at) }.onError { return Err(it) }
    return removeOrFailure(name, folder = true)?.let { Err(writeFailed(at, it)) } ?: Ok(Unit)
}

/** Removes [name] in this folder, answering why it could not, or null once it is gone, also when it was already. */
private fun HeldFolder.removeOrFailure(
    name: OsString,
    folder: Boolean,
): Exception? = try {
    remove(name, folder)
    null
} catch (e: Exception) {
    e.takeUnless { it.ioCause() == SystemCause.NotFound }
}

/**
 * Creates this directory and any missing parents, like `mkdir -p`. Succeeds when it already exists as a
 * directory or a symlink to one, also when another process creates it at the same time. A file at the path, or
 * in place of one of its parents, is [FileError.NotADirectory] naming that file, and a path that may not be
 * looked up at all is [FileError.Inaccessible] naming that path. A symlink whose target is missing, at the path or in
 * place of a parent, is [FileError.WriteFailed] naming the link, and its target is not created. Every missing level
 * the path passes through is made as written, a `.` or `..` in it included:
 * `(dir / "a" / "ok" / "..").createDirectories()` makes `dir/a` and `dir/a/ok`.
 *
 * @param ownerOnly makes each level this call creates usable by its owner alone, `700`, from the moment it exists, as
 *   the XDG base directory spec asks of a missing base folder; a level already there keeps its permissions, so check
 *   one that must stay private yourself, as [singleInstance] checks its `state`. It applies on Linux, Apple, Android
 *   and the JVM on a file system with POSIX permissions, and Windows ignores it.
 */
public fun Path.createDirectories(ownerOnly: Boolean = false): EmptyResult<FileError> {
    refusedPath()?.let { return it }
    return makeFolders(this, pathFolderMode(ownerOnly))
}

/**
 * Makes [folder] and every missing level it passes through as written, as `mkdir -p` does, so `a/../b` makes `a` and
 * then `b`, each with [mode] as [makeFolder] takes it, and [folder] itself with [folderMode]. A [folder] ending in `.`
 * or `..` names a level it passes through, so every level then takes [folderMode]. A level that could not be made is
 * [FileError.WriteFailed] naming that level.
 */
internal fun makeFolders(
    folder: Path,
    mode: Int = FOLDER_MODE,
    folderMode: Int = mode,
): EmptyResult<FileError.WriteFileError> {
    val above = if (folder.endsInDotName()) folderMode else mode
    val missing = missingLevels(folder).getOrElse { return Err(it) }
    for (level in missing.asReversed()) {
        val failure = try {
            val _ = makeFolder(level, if (level == folder) folderMode else above)
            continue
        } catch (e: Exception) {
            e
        }
        // A level another process made since the failure is a folder all the same, and a file put there says so.
        val held = when (val here = level.directoryHere()) {
            is Result.Success -> here.value
            is Result.Error -> return here
        }
        if (!held) return Err(writeFailed(level, failure))
    }
    return Ok(Unit)
}

/**
 * The levels [makeFolders] makes for [folder], deepest first, or why one can be none: it is something other than a
 * folder, or cannot be looked up.
 */
private fun missingLevels(folder: Path): Result<List<Path>, FileError.WriteFileError> {
    val missing = mutableListOf<Path>()
    // Only the levels below the deepest existing directory: on Windows, an ancestor can be a UNC server name.
    for (level in generateSequence(folder) { it.levelAbove() }) {
        if (level.endsInDotName()) continue
        if (level.directoryHere().getOrElse { return Err(it) }) break
        missing += level
    }
    return Ok(missing)
}

/** The level [makeFolders] looks at after this one: the folder a trailing `.` names, else the folder this is in. */
private fun Path.levelAbove(): Path? = withoutTrailingDotOrNull() ?: folderOrNull()

/**
 * Whether a directory is already at this path. A path nothing is at answers false, and one holding something
 * else is [FileError.NotADirectory]. One that could not be looked up answers neither, since treating it as
 * missing would ask for a level that may well be there.
 */
private fun Path.directoryHere(): Result<Boolean, FileError.WriteFileError> = metadata().fold(
    onSuccess = { if (it.type == FileType.Directory) Ok(true) else Err(FileError.NotADirectory(this, typeOf(it))) },
    onError = { if (it is FileError.NotFound) Ok(false) else Err(it) },
)

/** What undoing a failed write has to do, so that having neither a backup nor a new file cannot be asked for. */
internal sealed interface Undo {
    /** The file was there, so the backup at [backup], still open as [copy], holds what it held to put back. */
    data class Restore(
        val backup: Path,
        val copy: HeldFile,
    ) : Undo

    /** The file was new, so whatever the write left at the path is removed. */
    data object Remove : Undo
}

/**
 * Undoes a write that failed after emptying the file [name] in [folder], which also holds the backup, as [undo] says.
 * Answers the failure that stopped it, marked with the path it was refused at as [failingAt] marks it, or null when
 * it worked.
 *
 * Copying the backup back writes into the file itself, so it keeps its inode, owner and other hard links. That can
 * fail for reasons of its own, such as the file no longer being writable, and they are not the ones the write failed
 * for. The backup is read through the open it was made with, and deleted only once its content is back.
 */
internal fun undoFailure(
    undo: Undo,
    folder: WriteFolder,
    name: OsString,
): Exception? = try {
    val over = folder.pathOf(name)
    when (undo) {
        is Undo.Restore -> {
            val failed = undo.copy
                .source()
                .buffered()
                .use { source -> source.putBackInto { folder.openSink(name, append = false) } }
            when (failed) {
                null -> Unit
                is PutBackFailure.Unread -> throw LocatedFailure(FailedAt.Backup(undo.backup), failed.failure)
                else -> throw LocatedFailure(FailedAt.LinkTarget(over), failed.failure)
            }
            undo.copy.closeQuietly()
            folder.deleteQuietly(undo.backup.nameOrEmpty())
        }
        // A path that cannot be looked up is tried anyway, so its own failure is reported instead of ignored.
        Undo.Remove -> failingAt(FailedAt.LinkTarget(over)) { if (!folder.isGone(name)) folder.delete(name) }
    }
    null
} catch (e: Exception) {
    e
}

/**
 * This new copy with [permissions] put on it, when there are any, and then everything [open] opens, handed back still
 * open; closed again when either fails.
 */
internal fun HeldFile.filledFrom(
    permissions: () -> Int?,
    open: () -> RawSource,
): HeldFile {
    try {
        permissions()?.let { setPermissions(it) }
        open()
            .buffered()
            .use { source ->
                sink()
                    .buffered()
                    .use { it.transferFrom(source) }
            }
    } catch (e: Exception) {
        closeQuietly()
        throw e
    }
    return this
}

/**
 * Replaces the content of the file [open] opens, emptied, for writing with what is left in this backup, in the file
 * itself, so its inode, owner and other hard links stay. Answers the step that failed, or null.
 */
internal fun Source.putBackInto(open: () -> RawSink): PutBackFailure? {
    try {
        // Read first, so a backup that cannot be read empties nothing.
        val _ = request(1)
    } catch (e: Exception) {
        return PutBackFailure.Unread(e)
    }
    val sink = try {
        open()
    } catch (e: Exception) {
        return PutBackFailure.NotOpened(e)
    }
    return try {
        sink
            .buffered()
            .use { it.transferFrom(this) }
        null
    } catch (e: Exception) {
        PutBackFailure.NotWritten(e)
    }
}

/** The step of [putBackInto] that failed, with its [failure]. */
internal sealed interface PutBackFailure {
    val failure: Exception

    /** The backup could not be read, so the file was left as it was. */
    data class Unread(override val failure: Exception) : PutBackFailure

    /** The file could not be opened, so it was left as it was. */
    data class NotOpened(override val failure: Exception) : PutBackFailure

    /** Writing the file failed after it was emptied. */
    data class NotWritten(override val failure: Exception) : PutBackFailure
}

/**
 * Whether nothing is at this path, links followed, so a symlink whose target is missing is gone; as against a lookup
 * that could not say which.
 */
internal fun Path.isGone(): Boolean = metadata().errorOrNull() is FileError.NotFound

/** Whether nothing at all is at this path, links not followed, so not even a symlink whose target is missing. */
internal fun Path.isVacant(): Boolean = fileType(followLinks = false).errorOrNull() is FileError.NotFound

/** Closes this once its outcome is decided, which a close that fails cannot change. */
internal fun AutoCloseable.closeQuietly() {
    try {
        close()
    } catch (_: Exception) {
        // Nothing left to report it to: what was written or read is already answered for.
    }
}

private data class HeldTemp(val path: Path, val file: HeldFile)
