package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.Component
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.entry
import com.fromwau.kern.path.printed
import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.flatMap
import com.fromwau.kern.result.getOrElse
import com.fromwau.kern.result.getOrNull
import com.fromwau.kern.result.map
import com.fromwau.kern.result.mapError
import com.fromwau.kern.result.onError
import com.fromwau.kern.text.InternalKernApi
import com.fromwau.kern.text.decodeUtf8
import com.fromwau.kern.text.encodeUtf8
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.time.Duration
import kotlin.time.Instant
import kotlin.time.TimeSource
import kotlinx.io.RawSource
import kotlinx.io.Sink

/**
 * A [Writer] on this folder, which every file, folder, link and lock of yours below it goes through. The folder and
 * each missing level on the way are made `755`, or narrower as the umask says. A symlink here whose target is missing
 * stays: the folder it leads to is made, with each missing level above it, and is the writer's root. Through a chain
 * of such links, that is the folder the last one leads to. A target lying below another dangling link makes nothing.
 *
 * ```kotlin
 * dirs.data.writer().getOrElse { return warn(it) }.use { data ->
 *     data.writeText("notes/today.md", text).onError { println("not saved: $it") }
 * }
 * ```
 *
 * @param create false makes nothing, for a folder that must already be there, such as a backup disk's mount point.
 * @return the writer, its [Writer.root] this folder's real path; [FileError.NotFound] naming this path for a missing
 *   folder or a symlink whose target is missing with `create = false`; [FileError.NotADirectory] when something else
 *   is there, or naming a file the target of a dangling link lies below; [FileError.WriteFailed] naming a dangling
 *   link the target lies below; [FileError.Inaccessible] with [SystemCause.Loop] for links that go round, or with
 *   [SystemCause.Denied] for a link another user left in a sticky folder everyone may write, such as `/tmp`; or what
 *   making or resolving the folder answers.
 */
public fun Path.writer(create: Boolean = true): Result<Writer, FileError> = newWriter(rootRule = null, create)

/**
 * A private [Writer] on this folder: what it makes is for its owner alone, and it refuses a root or a file someone
 * else may change or read, as [Writer.isPrivate] describes. The folder is made `700` and each missing level above it
 * `755`, or narrower as the umask says, as [writer] makes them; with `create = false` nothing is made. Run `chmod 700`
 * on a folder others may read before using it here.
 *
 * ```kotlin
 * dirs.config.privateWriter().getOrElse { return warn(it) }.use { secrets ->
 *     secrets.writeText("token", token).onError { println("token not saved: $it") }
 * }
 * ```
 *
 * @return the writer; [FileError.Refused] naming the folder when another user owns it or its group or everyone else may
 *   write or read it, with [FileError.Refused.why] saying which; otherwise what [writer] answers.
 */
public fun Path.privateWriter(create: Boolean = true): Result<Writer, FileError> =
    newWriter(RootRule.Private, create)

/** What a private [Writer] refuses of its root, judged on every call. */
internal enum class RootRule {
    /** Another owner, or others who may write or read it. */
    Private,

    /** Another owner, or others who may write it, so a folder others may only read is taken. */
    Trusted,
}

/** Whether a writer under this rule is private: any rule makes it so, and only a shared writer has none. */
internal val RootRule?.isPrivate: Boolean get() = this != null

/**
 * A [Writer] on this folder, private under [rootRule] unless that is null, making the missing levels when [create]
 * says so. The root is the real path [realPathOf] gives. A link here is followed only where
 * [checkedChainEnd] takes it by its [owners]; without them, as for a [Reader], the system alone judges it.
 */
internal fun Path.newWriter(
    rootRule: RootRule?,
    create: Boolean,
    asked: Path = this,
    realPathOf: (Path) -> Result<Path, FileError.LookupError> = { it.realPath() },
    owners: LinkOwners? = systemLinkOwners,
): Result<Writer, FileError> {
    refusedPath()?.let { return it }
    val checkedEnd = checkedChainEnd(owners).getOrElse { return Err(it) }?.path
    // The target a dangling link leads to, once made, is reached by its path: Windows may refuse to follow the link.
    var reached = this
    if (create) {
        val end = if (isSymlink(this)) checkedEnd else null
        end?.fileAbove()?.let { return Err(it) }
        if (end != null && isGone()) reached = end
        val folderMode = writerFolderMode(rootRule.isPrivate)
        makeFolders(reached, SHARED_FOLDER_MODE, folderMode).onError { return Err(it) }
    } else {
        val type = fileType().getOrElse { return Err(it) }
        if (type != FileType.Directory) return Err(FileError.NotADirectory(this, type))
    }
    val real = realPathOf(reached).getOrElse { return Err(it) }
    val root = try {
        if (owners == null || checkedEnd == null) real else checkedEnd.realEntryOr(real, owners)
    } catch (e: Exception) {
        return Err(inaccessible(this, e))
    }
    return writerAt(root, rootRule, asked)
}

/**
 * [FileError.NotADirectory] naming the first level above this path, from the top, that is there and is no folder, or
 * null. Each level is looked up on its own, since a lookup through a file fails differently on each platform and JDK.
 */
private fun Path.fileAbove(): FileError.NotADirectory? {
    for (level in generateSequence(folderOrNull()) { it.folderOrNull() }.toList().asReversed()) {
        val type = try {
            ownFileTypeAt(level)
        } catch (_: Exception) {
            return null
        } ?: return null
        if (type != FileType.Directory && type != FileType.Symlink) return FileError.NotADirectory(level, type)
    }
    return null
}

/**
 * A [Writer] rooted at [root], a path no link leads through, private under [rootRule] unless that is null. Nothing is
 * made, and a link at [root] itself is never followed: it is [FileError.FolderReplaced], as a missing folder is.
 */
internal fun writerAt(
    root: Path,
    rootRule: RootRule?,
    asked: Path = root,
): Result<Writer, FileError> {
    var pin: FolderPin? = null
    val made = try {
        openLevel(root).use { level ->
            val held = pinFolder(root, expected = level.key()).also { pin = it }
            val key = held.key
            val writer = Writer(root, root, rootRule, rootKey = key, boundaryKey = key, pins = listOf(held))
            writer.refusedRoot(level, asked)?.let { Err(it) } ?: Ok(writer)
        }
    } catch (_: LevelMoved) {
        Err(FileError.FolderReplaced(root))
    } catch (e: Exception) {
        Err(inaccessible(root, e))
    }
    if (made is Result.Error) pin?.close()
    return made
}

/**
 * Writes, reads, moves, removes and locks below one folder, its [root], so a name you hand it can never reach outside.
 * Make one with [writer] or [privateWriter] and [close] it once done, best with `use`. It holds its root open while
 * it lives, so the folder cannot be freed and its (device, inode) given to a new folder at its path that would pass
 * for the root. A child writer holds the boundary it keeps too. Closing a writer leaves the writers made from it
 * open, so close each on its own. After [close], every call answers [FileError.Closed]. It reads as the [Reader] it
 * is, and [reader] hands code that only reads a view that cannot write.
 *
 * The rules every call keeps:
 * - A name is a relative path such as `"logs/app.log"`, checked by [relativePathProblem] before anything is looked
 *   at. One it refuses is [FileError.InvalidRelativePath] and nothing is touched. A name shaped like a write's
 *   leftover, [NameProblem.LeftoverName], is refused only by a call that would make an entry there, so a leftover
 *   can still be read, moved away and removed. So is one after the first that reads as a drive on Windows, as in
 *   `sub/c:y`, [NameProblem.DriveRelative].
 * - Every call opens the root again and makes sure it is still the folder this writer was made for. One moved, removed
 *   or replaced is [FileError.FolderReplaced], and nothing is done.
 * - A symlink among the folders on the way is followed only while where it leads stays below the root, or for a
 *   child writer below the boundary of the writer it was made from. One that leads anywhere else is
 *   [FileError.Escapes] and nothing outside is touched. A symlink whose target steps out of those bounds on its way
 *   is refused, even when it comes back in.
 * - A symlink at the name itself is never written through. A write or an append refuses it unless asked to replace
 *   it, a lock replaces it with a regular file, [delete] and [move] act on the link, and a read follows it under the
 *   rule above.
 * - A write never changes the file in place unless you ask for it with `inPlace`, so other hard links to it keep their
 *   old content.
 * - A shared writer makes each folder `755` and each file `644` at most, `755` for an `executable` one or one copied
 *   with `keepAttributes`, its root, locks and appended files included: the umask may narrow that but never widen it.
 *   A file a write replaces by rename keeps that file's own mode.
 *
 * On native Linux, macOS and iOS, and on the JVM and Android with `/proc` mounted, each call holds the folders on its
 * way open, so one another program swaps for a link meanwhile is never followed. On Windows, Node.js and WASI, and
 * where `/proc` is not mounted, such a folder can be followed, and the folder the link leads to written to or removed
 * from. Windows, native or under Node.js, and WASI
 * hold no folder open, since a held folder on Windows could not be removed or renamed and WASI cannot tell a Windows
 * host, so a root replaced by another folder can go unnoticed there.
 */
public class Writer internal constructor(
    override val root: Path,
    internal val boundary: Path,
    /** What this writer refuses of its root when it is private, or null for a shared one. */
    internal val rootRule: RootRule?,
    private val rootKey: FileKey?,
    internal val boundaryKey: FileKey?,
    /** The folders held open while this writer lives: its root, and its boundary when that is another folder. */
    private val pins: List<AutoCloseable>,
    /** Where [boundary] is placed once built, for a stage's writer and its children, whose errors name it; or null. */
    internal val placedBoundary: Path? = null,
) : Reader {
    @OptIn(ExperimentalAtomicApi::class)
    private val closed = AtomicBoolean(false)

    /** Lets go of the folders this writer holds, once; every call after it answers [FileError.Closed]. */
    @OptIn(ExperimentalAtomicApi::class)
    override fun close() {
        if (closed.compareAndSet(expectedValue = false, newValue = true)) pins.forEach { it.close() }
    }

    /** [FileError.Closed] naming the root once this writer is closed, or null. */
    @OptIn(ExperimentalAtomicApi::class)
    private fun closedError(): Err<FileError>? = if (closed.load()) Err(shown(FileError.Closed(root))) else null

    /** This writer's reads alone, as a [Reader] that cannot be cast back to a [Writer]. */
    public val reader: Reader = ReadOnlyReader(this, ownsWriter = false)

    /**
     * Whether this writer is private. A private one makes files `600` and folders `700`, and refuses a root another
     * user owns or whose group or everyone else may write or read it, judged on every call. It reads only what
     * [readText] with `trusted` reads, and only a file its group and everyone else may not read, which is otherwise
     * [FileError.Refused] with [RefusedBecause.OthersMayRead]. The private writers [singleInstance] and
     * [clearStaleTempRuns] work through take a root others may only read. On Windows, which keeps no such permissions,
     * it is the same as a shared one.
     */
    public val isPrivate: Boolean get() = rootRule.isPrivate

    override fun toString(): String = printed("Writer", "root" to root, "isPrivate" to isPrivate)

    /** The mode each folder this writer makes is made with. */
    internal val folderMode: Int get() = writerFolderMode(isPrivate)

    /**
     * Replaces the file [name] with [text] as UTF-8, creating it and the missing folders on the way. By default a new
     * file holding [text] is renamed over it, `.<name>.<id>.tmp` beside it until then, so a reader sees the old content
     * or the new and never part of it, and other hard links keep the old content. The new file gets the old one's
     * permissions and group.
     *
     * A [Leftover.Backup] of this file beside it, which a killed in-place write leaves, stops the write until you
     * [restore] or [discard] it, so its old content is never lost to a write that does not know of it: one listing of
     * the folder per write, and a folder that cannot be listed lets the write go ahead. Temps and partial backups never
     * stop it, and it leaves them where they are.
     *
     * Two writes of one file at the same time race, and the last rename wins. While the first is an in-place write
     * still running, its backup sits beside the file, so the second may answer [FileError.PendingBackup].
     *
     * @param inPlace writes into the file itself, keeping its inode, owner and hard links, as [WriteMode.InPlace]
     *   describes: a backup `.<name>.<id>.bak` is made first and put back when the write fails. A symlink at [name]
     *   that [replaceLink] lets go is still replaced by rename.
     * @param executable gives the file an execute bit for each class that may read it.
     * @param replaceLink puts the new file in place of a symlink at [name], which is otherwise refused. The link goes
     *   as a link, and what it leads to, inside the root or anywhere else, is never written.
     * @param modifiedAt gives the file this modification time: the new file gets it before it takes the name, and an
     *   in-place write sets it once the content is written. Null leaves the time the write gives it.
     * @return the [Written] way, [WriteWay.Renamed] or [WriteWay.InPlace], with the info of the file written;
     *   [FileError.NotRegularFile] when a folder, a symlink without [replaceLink] or anything else that is no file is
     *   at [name], with nothing touched; [FileError.PendingBackup] when a backup of this file is beside it, with
     *   nothing written; [FileError.NameTooLong] for an in-place write of a name too long for its backup; or why the
     *   folders or the file could not be made or written.
     */
    public fun writeText(
        name: String,
        text: String,
        inPlace: Boolean = false,
        executable: Boolean = false,
        replaceLink: Boolean = false,
        modifiedAt: Instant? = null,
    ): Result<Written, FileError> =
        writeBytes(name, text.encodeUtf8(), inPlace, executable, replaceLink, modifiedAt)

    /** [writeText] for a name [list] gave, which may not be text. */
    public fun writeText(
        name: OsString,
        text: String,
        inPlace: Boolean = false,
        executable: Boolean = false,
        replaceLink: Boolean = false,
        modifiedAt: Instant? = null,
    ): Result<Written, FileError> =
        writeBytes(name, text.encodeUtf8(), inPlace, executable, replaceLink, modifiedAt)

    /** [writeText] for raw bytes, with the same rules and answers. */
    public fun writeBytes(
        name: String,
        bytes: ByteArray,
        inPlace: Boolean = false,
        executable: Boolean = false,
        replaceLink: Boolean = false,
        modifiedAt: Instant? = null,
    ): Result<Written, FileError> = refusedText(name, makes = true)
        ?: writeBytes(OsString(name), bytes, inPlace, executable, replaceLink, modifiedAt)

    /** [writeBytes] for a name [list] gave, which may not be text. */
    public fun writeBytes(
        name: OsString,
        bytes: ByteArray,
        inPlace: Boolean = false,
        executable: Boolean = false,
        replaceLink: Boolean = false,
        modifiedAt: Instant? = null,
    ): Result<Written, FileError> =
        write(name, inPlace, executable, replaceLink, kept = null, modifiedAt) { it.write(bytes) }

    /**
     * [writeBytes] by rename, the new file given exactly [permissions] before any content goes in, for a kern module
     * that keeps a file with a mode of its own, as exec keeps its spawn helper `r-x------`.
     */
    @InternalKernApi
    public fun writeBytesWith(
        name: String,
        bytes: ByteArray,
        permissions: Permissions,
    ): Result<Written, FileError> =
        refusedText(name, makes = true) ?: writeBytesWith(OsString(name), bytes, permissions)

    /** [writeBytesWith] for a name [list] gave, which may not be text. */
    @InternalKernApi
    public fun writeBytesWith(
        name: OsString,
        bytes: ByteArray,
        permissions: Permissions,
    ): Result<Written, FileError> = write(
        name = name,
        inPlace = false,
        executable = false,
        replaceLink = false,
        kept = null,
        modifiedAt = null,
        permissions = permissions.bits,
    ) { it.write(bytes) }

    /**
     * Copies the file at [source], a path of your choosing that may lie anywhere, to [name] below the root, as
     * [writeText] writes it. The content is streamed, never held in memory whole.
     *
     * @param keepAttributes gives the copy [source]'s modification time and, unless the writer is private, its
     *   permission bits within `755`: no write for the group and everyone else, and no setuid, setgid or sticky bit.
     * @param executable gives the copy an execute bit for each class that may read it.
     * @param replaceLink puts the copy in place of a symlink at [name], as [writeText] takes it.
     * @param modifiedAt gives the copy this modification time before it takes the name, in place of the one
     *   [keepAttributes] carries over.
     * @return [Written] with [WriteWay.Renamed]; [FileError.NotFound], [FileError.NotRegularFile] or
     *   [FileError.Inaccessible] naming [source] when it is no file this process may read, before anything below the
     *   root is touched; or what [writeText] answers.
     */
    public fun copyFrom(
        source: Path,
        name: String,
        keepAttributes: Boolean = false,
        executable: Boolean = false,
        replaceLink: Boolean = false,
        modifiedAt: Instant? = null,
    ): Result<Written, FileError> = refusedText(name, makes = true)
        ?: copyFrom(source, OsString(name), keepAttributes, executable, replaceLink, modifiedAt)

    /** [copyFrom] to a name [list] gave, which may not be text. */
    public fun copyFrom(
        source: Path,
        name: OsString,
        keepAttributes: Boolean = false,
        executable: Boolean = false,
        replaceLink: Boolean = false,
        modifiedAt: Instant? = null,
    ): Result<Written, FileError> {
        refusedToMake(name)?.let { return it }
        val found = source.metadata().getOrElse { return Err(it) }
        if (found.type != FileType.Regular) return Err(FileError.NotRegularFile(source, source.typeOf(found)))
        val opened = source.openSource().getOrElse { return Err(it) }
        return copyOpened(source, opened, name, keepAttributes, executable, replaceLink, modifiedAt)
    }

    /**
     * [copyFrom] of a file a walk yielded, opened where the walk saw it as [WalkEntry.File.openRead] opens it, so a
     * folder swapped for a link since is never copied through. Its content, time and permission bits are read from
     * that one open file.
     *
     * @return what [copyFrom] answers; or what [WalkEntry.File.openRead] answers when [source] cannot be opened there,
     *   before anything below the root is touched.
     */
    public fun copyFrom(
        source: WalkEntry.File,
        name: String,
        keepAttributes: Boolean = false,
        executable: Boolean = false,
        replaceLink: Boolean = false,
        modifiedAt: Instant? = null,
    ): Result<Written, FileError> = refusedText(name, makes = true)
        ?: copyFrom(source, OsString(name), keepAttributes, executable, replaceLink, modifiedAt)

    /** [copyFrom] of a file a walk yielded to a name [list] gave, which may not be text. */
    public fun copyFrom(
        source: WalkEntry.File,
        name: OsString,
        keepAttributes: Boolean = false,
        executable: Boolean = false,
        replaceLink: Boolean = false,
        modifiedAt: Instant? = null,
    ): Result<Written, FileError> {
        refusedToMake(name)?.let { return it }
        val opened = source.openSource().getOrElse { return Err(it) }
        return copyOpened(source.path, opened, name, keepAttributes, executable, replaceLink, modifiedAt)
    }

    /** Copies [opened], the file [source], to [name], and closes it. */
    private fun copyOpened(
        source: Path,
        opened: FileSource,
        name: OsString,
        keepAttributes: Boolean,
        executable: Boolean,
        replaceLink: Boolean,
        modifiedAt: Instant?,
    ): Result<Written, FileError> = try {
        val kept = if (keepAttributes) opened.keptAttributes(source).getOrElse { return Err(it) } else null
        write(name, inPlace = false, executable, replaceLink, kept, modifiedAt) { it.transferFrom(opened) }
    } finally {
        opened.closeQuietly()
    }

    override fun readText(
        name: String,
        maxBytes: Long?,
        trusted: Boolean,
        streams: Boolean,
    ): Result<String, FileError> = readBytes(name, maxBytes, trusted, streams).map { it.decodeUtf8() }

    override fun readText(
        name: OsString,
        maxBytes: Long?,
        trusted: Boolean,
        streams: Boolean,
    ): Result<String, FileError> = readBytes(name, maxBytes, trusted, streams).map { it.decodeUtf8() }

    override fun readBytes(
        name: String,
        maxBytes: Long?,
        trusted: Boolean,
        streams: Boolean,
    ): Result<ByteArray, FileError> = refusedText(name) ?: readBytes(OsString(name), maxBytes, trusted, streams)

    override fun readBytes(
        name: OsString,
        maxBytes: Long?,
        trusted: Boolean,
        streams: Boolean,
    ): Result<ByteArray, FileError> = read(name, trusted, streams) { path, opened -> path.readOpened(opened, maxBytes) }

    override fun readPrefix(
        name: String,
        maxBytes: Long,
        trusted: Boolean,
        streams: Boolean,
    ): Result<ByteArray, FileError> = refusedText(name) ?: readPrefix(OsString(name), maxBytes, trusted, streams)

    override fun readPrefix(
        name: OsString,
        maxBytes: Long,
        trusted: Boolean,
        streams: Boolean,
    ): Result<ByteArray, FileError> = read(name, trusted, streams) { path, opened ->
        SourceReadFile(path, opened).use { it.prefix(maxBytes) }
    }

    override fun openRead(
        name: String,
        trusted: Boolean,
        streams: Boolean,
    ): Result<ReadFile, FileError> = refusedText(name) ?: openRead(OsString(name), trusted, streams)

    override fun openRead(
        name: OsString,
        trusted: Boolean,
        streams: Boolean,
    ): Result<ReadFile, FileError> = read(name, trusted, streams) { path, opened ->
        val file = SourceReadFile(path, opened)
        Ok(if (placedBoundary == null) file else ShownReadFile(file, ::shown))
    }

    override fun readSymlink(name: String): Result<Path, FileError> = refusedText(name) ?: readSymlink(OsString(name))

    override fun readSymlink(name: OsString): Result<Path, FileError> = readSymlinkWith(name) { level, entry ->
        level.readLink(entry)
    }

    /** [readSymlink], with the link at a name in a folder read by [read], which throws why it cannot be read. */
    internal fun readSymlinkWith(
        name: OsString,
        read: (Level, OsString) -> Path,
    ): Result<Path, FileError> = named(name) { session ->
        val spot = session.walk(name, LastName.Entry, makeFolders = false).getOrElse { return@named Err(it) }
        val path = root / name
        when (val there = spot.level.typeOrError(spot.name, path).getOrElse { return@named Err(it) }) {
            FileType.Symlink -> Unit
            null -> return@named Err(FileError.NotFound(path))
            else -> return@named Err(FileError.NotASymlink(path, there))
        }
        try {
            Ok(read(spot.level, spot.name))
        } catch (e: Exception) {
            val ownInfo = { _: Path ->
                try {
                    Ok(spot.level.infoOf(spot.name))
                } catch (lookUp: Exception) {
                    path.inaccessibleUnlessGone(lookUp)
                }
            }
            path.afterFailedLinkRead(e, ownInfo).flatMap { Err(FileError.NotASymlink(path, it.type)) }
        }
    }

    override fun realName(name: String): Result<OsString?, FileError> = refusedText(name) ?: realName(OsString(name))

    override fun realName(name: OsString): Result<OsString?, FileError> = named(name) { session ->
        val spot = session.walk(name, LastName.Followed, makeFolders = false, trusted = isPrivate)
            .getOrElse { return@named Err(it) }
        val path = root / name
        if (spot.level.typeOrError(spot.name, path).getOrElse { return@named Err(it) } == null) {
            return@named Err(FileError.NotFound(path))
        }
        // A child writer follows a link up to its boundary, which can be a place no name below the root reaches.
        val real = spot.level.pathOf(spot.name).namedEntry()
        val below = real.relativeToOrNull(root) ?: return@named Err(FileError.Escapes(path, boundary, real))
        Ok(below.writerName().takeUnless { it.isEmpty() })
    }

    override fun list(folder: String?): Result<List<OsString>, FileError> {
        if (folder == null) return inSession(root) { session -> namesIn(session.rootLevel, folder = null) }
        return refusedText(folder) ?: list(OsString(folder))
    }

    override fun list(folder: OsString): Result<List<OsString>, FileError> = named(folder) { session ->
        val level = session.folder(folder, makeFolders = false).getOrElse { return@named Err(it) }
        namesIn(level, folder)
    }

    /** The names in [level], the folder [list] reached for [folder], in name order. */
    private fun namesIn(
        level: Level,
        folder: OsString?,
    ): Result<List<OsString>, FileError> = try {
        val names = level.list().sorted()
        Ok(if (folder == null) names else names.map { folder + "/" + it })
    } catch (e: Exception) {
        Err(listFailed(folder?.let { root / it } ?: root, e))
    }

    override fun info(
        name: String,
        followLinks: Boolean,
    ): Result<FileInfo, FileError> = refusedText(name) ?: info(OsString(name), followLinks)

    override fun info(
        name: OsString,
        followLinks: Boolean,
    ): Result<FileInfo, FileError> = named(name) { session ->
        val last = if (followLinks) LastName.Followed else LastName.Entry
        val spot = session.walk(name, last, makeFolders = false).getOrElse { return@named Err(it) }
        val path = root / name
        try {
            Ok(spot.level.infoOf(spot.name))
        } catch (e: Exception) {
            Err(e.lookUpError(path))
        }
    }

    /**
     * Opens the file [name] for appending, creating it and the missing folders on the way, as [openAppend] on a path
     * does. A private writer makes the file `600`, or narrows one already there to it. A backup of the file beside it
     * does not stop an append, which never replaces what the file holds.
     *
     * @param reopen with [Reopen.WhenMoved], each reopen goes through this writer again, under the same rules, so a
     *   reopen that finds a symlink at [name] without [replaceLink] is that append's error, and nothing is appended.
     * @param replaceLink puts a new empty file in place of a symlink at [name], which is otherwise refused. What the
     *   link leads to is never appended to.
     * @return the open file; [FileError.NotRegularFile] when a folder, a symlink without [replaceLink] or anything else
     *   that is no file is at [name]; or why it could not be opened or made.
     */
    public fun openAppend(
        name: String,
        reopen: Reopen = Reopen.Never,
        replaceLink: Boolean = false,
    ): Result<AppendFile, FileError> = refusedText(name) ?: openAppend(OsString(name), reopen, replaceLink)

    /** [openAppend] for a name [list] gave, which may not be text. */
    public fun openAppend(
        name: OsString,
        reopen: Reopen = Reopen.Never,
        replaceLink: Boolean = false,
    ): Result<AppendFile, FileError> = when (reopen) {
        Reopen.Never -> openAppendOnce(name, replaceLink)
        is Reopen.WhenMoved -> openAppendOnce(name, replaceLink).map { opened ->
            shownAppend(ReopeningAppendFile(opened, reopen, TimeSource.Monotonic) { openAppendOnce(name, replaceLink) })
        }
    }

    /**
     * [openAppend] with `replaceLink`, but a file it makes is `600`, also below a shared writer. One already there is
     * opened as [openAppend] opens it. For a kern module that decides with [giveAccess] who else may reach the file.
     */
    @InternalKernApi
    public fun openAppendPrivately(name: String): Result<AppendFile, FileError> =
        refusedText(name) ?: openAppendOnce(OsString(name), replaceLink = true, newMode = OWNER_READ_WRITE)

    /** [file] as this writer's errors name its paths, as [shown] names them. */
    private fun shownAppend(file: AppendFile): AppendFile =
        if (placedBoundary == null) file else ShownAppendFile(file, ::shown)

    private fun openAppendOnce(
        name: OsString,
        replaceLink: Boolean,
        newMode: Int = SHARED_FILE_MODE,
    ): Result<AppendFile, FileError> = named(name) { session ->
        val spot = session.fileToOpen(name, replaceLink).getOrElse { return@named Err(it) }
        spot.level
            .openAppend(spot.name, ownerOnlyFileMode(isPrivate), newMode)
            .map(::shownAppend)
    }

    /**
     * Removes the file, symlink or empty folder [name]. A link goes as a link, whatever it leads to.
     *
     * @return `Ok` once it is gone; [FileError.NotFound] when nothing is there; [FileError.WriteFailed] when it could
     *   not be removed, such as a folder that still holds entries.
     */
    public fun delete(name: String): EmptyResult<FileError> = refusedText(name) ?: delete(OsString(name))

    /** [delete] for a name [list] gave, which may not be text. */
    public fun delete(name: OsString): EmptyResult<FileError> = named(name) { session ->
        val spot = session.walk(name, LastName.Entry, makeFolders = false).getOrElse { return@named Err(it) }
        val path = root / name
        val there = try {
            spot.level.typeOf(spot.name) ?: return@named Err(FileError.NotFound(path))
        } catch (e: Exception) {
            return@named Err(inaccessible(path, e))
        }
        try {
            spot.level.remove(spot.name, folder = there == FileType.Directory)
            Ok(Unit)
        } catch (e: Exception) {
            Err(e.removalError(path))
        }
    }

    /**
     * Removes [name] and, when it is a folder, everything below it, like `rm -rf`. Every entry goes as it is, so a
     * symlink is removed as a link and what it leads to stays. Nothing at [name] is `Ok`.
     *
     * @return `Ok` once it is gone; the first failure otherwise, which can leave part of the tree behind.
     */
    public fun deleteRecursively(name: String): EmptyResult<FileError> =
        refusedText(name) ?: deleteRecursively(OsString(name))

    /** [deleteRecursively] for a name [list] gave, which may not be text. */
    public fun deleteRecursively(name: OsString): EmptyResult<FileError> = named(name) { session ->
        val spot = when (val walked = session.walk(name, LastName.Entry, makeFolders = false)) {
            is Result.Success -> walked.value
            is Result.Error -> return@named if (walked.error is FileError.NotFound) Ok(Unit) else walked
        }
        removeTree(spot.level, spot.name, root / name)
    }

    /** Removes each entry in the root as [deleteRecursively] removes it, whatever its name, and leaves the root. */
    internal fun clearRoot(): EmptyResult<FileError> = inSession(root) { session ->
        val level = session.rootLevel
        val entries = try {
            level.list()
        } catch (e: Exception) {
            return@inSession Err(listFailed(root, e))
        }
        for (entry in entries) removeTree(level, entry, root.entry(entry)).onError { return@inSession Err(it) }
        Ok(Unit)
    }

    private fun removeTree(
        level: Level,
        name: OsString,
        path: Path,
        looks: Int = LOOKS_PER_NAME,
    ): EmptyResult<FileError> {
        val there = try {
            level.typeOf(name) ?: return Ok(Unit)
        } catch (e: Exception) {
            return Err(inaccessible(path, e))
        }
        if (there == FileType.Directory) {
            val folder = try {
                level.child(name)
            } catch (e: LevelMoved) {
                // Replaced by something else since it was looked at, which is removed as what it is now.
                if (looks > 1) return removeTree(level, name, path, looks - 1)
                return Err(FileError.Inaccessible(path, SystemCause.Other, e))
            } catch (e: Exception) {
                return Err(inaccessible(path, e))
            }
            folder.use {
                val entries = try {
                    it.list()
                } catch (e: Exception) {
                    return Err(listFailed(path, e))
                }
                for (entry in entries) {
                    val removed = removeTree(it, entry, path.entry(entry))
                    if (removed is Result.Error) return removed
                }
            }
        }
        return try {
            level.remove(name, folder = there == FileType.Directory)
            Ok(Unit)
        } catch (e: Exception) {
            if (e.ioCause() == SystemCause.NotFound) Ok(Unit) else Err(e.removalError(path))
        }
    }

    /**
     * Moves the file, folder or symlink [name] to [toName], both below the root, in one step, making the missing
     * folders on the way to [toName]. A link moves as a link, and a link at [toName] is replaced as one; a file at
     * [toName] is replaced too. A file or link moved onto a folder is [FileError.NotRegularFile] naming [toName], and a
     * folder moved onto anything but a folder is [FileError.NotADirectory]. Under WASI on a Windows host, a file kern
     * holds open, such as an [AppendFile], cannot be moved or replaced until it is closed, as for [Path.moveTo].
     *
     * @return `Ok` once moved; [FileError.NotFound] when nothing is at [name], before any folder is made; or
     *   [FileError.WriteFailed] naming [toName] when the move itself failed; on Windows native,
     *   [FileError.RestoreFailed] naming [toName] when a failed move removed a link to a folder there and could not
     *   make it again.
     */
    public fun move(
        name: String,
        toName: String,
    ): EmptyResult<FileError> {
        refusedText(toName, makes = true)?.let { return it }
        // The name moved is judged once the name it moves to passed, as the units call judges them.
        if (toName.relativePathProblem() == null) refusedText(name)?.let { return it }
        return move(OsString(name), OsString(toName))
    }

    /** [move] for names [list] gave, which may not be text. */
    public fun move(
        name: OsString,
        toName: OsString,
    ): EmptyResult<FileError> {
        refusedToMake(toName)?.let { return it }
        return named(name) { session ->
            val from = session.walk(name, LastName.Entry, makeFolders = false).getOrElse { return@named Err(it) }
            val moving = try {
                from.level.typeOf(from.name) ?: return@named Err(FileError.NotFound(root / name))
            } catch (e: Exception) {
                return@named Err(inaccessible(root / name, e))
            }
            val destination = root / toName
            val to = session.walk(toName, LastName.Entry, makeFolders = true, folderMode = folderMode)
                .getOrElse { return@named Err(it) }
            val there = try {
                to.level.typeOf(to.name)
            } catch (e: Exception) {
                return@named Err(inaccessible(destination, e))
            }
            moveRefusal(moving, there, destination)?.let { return@named Err(it) }
            try {
                from.level.move(from.name, to.level, to.name)
                Ok(Unit)
            } catch (e: Exception) {
                Err(writeFailed(destination, e))
            }
        }
    }

    /**
     * Makes the folder [name] and every missing level on the way, like `mkdir -p`; a private writer makes each `700`.
     * A folder already there, or a symlink to one below the root, is `Ok`.
     *
     * @return `Ok`; [FileError.NotADirectory] naming a file or anything else standing where a folder should be; or
     *   [FileError.WriteFailed] when a level could not be made.
     */
    public fun createDirectories(name: String): EmptyResult<FileError> =
        refusedText(name, makes = true) ?: createDirectories(OsString(name))

    /** [createDirectories] for a name [list] gave, which may not be text. */
    public fun createDirectories(name: OsString): EmptyResult<FileError> = named(name, makes = true) { session ->
        session.folder(name, makeFolders = true, folderMode = folderMode).map { }
    }

    /**
     * Points the symlink [name] at [target] in one step, so a reader following it finds the old target or the new and
     * never no link, as [switchSymlinkTo] does. With nothing at [name], the link is made there, and the missing folders
     * on the way too. A relative [target] is read from the link's folder, and it must stay below the root, as a link
     * a writer follows must: by its names alone, it may not step above the root at any point, even to come back in.
     * It need not exist yet. Only its names are judged, so a [target] that is itself a link leading out is switched
     * to, and a read through the new link is [FileError.Escapes].
     *
     * ```kotlin
     * data.switchSymlink("current", Path("releases/43")).onError { println("still on the old release: $it") }
     * ```
     *
     * @return `Ok`; [FileError.Escapes] for a [target] that steps out of the root, or an absolute one not below it,
     *   and [FileError.InvalidName] with [NameProblem.LinksToItself] for a [target] naming the link itself, both with
     *   nothing made, no folder on the way either; [FileError.NotRegularFile] for a folder at [name] and
     *   [FileError.AlreadyExists] for anything else there that is no link; [FileError.NameTooLong] naming
     *   [LongName.StagedLink] for a name over [MAX_STAGED_NAME_BYTES], too long for the new link's; or
     *   [FileError.WriteFailed] when the link could not be made or moved into place, with the new link as its
     *   [FailedAt.Temp]; or [FileError.RestoreFailed] naming [name] when Windows native removed the old link to a
     *   folder to replace it, the move failed, and the old link could not be put back.
     */
    public fun switchSymlink(
        name: String,
        target: Path,
    ): EmptyResult<FileError> = target.refusedLinkTarget()
        ?: refusedText(name, makes = true)
        ?: switchSymlink(OsString(name), target)

    /** [switchSymlink] for a name [list] gave, which may not be text. */
    public fun switchSymlink(
        name: OsString,
        target: Path,
    ): EmptyResult<FileError> = switchSymlinkWith(name, target) { folder, staged, onto ->
        folder.move(staged, folder, onto)
    }

    /** [switchSymlink], with the new link [moveIntoPlace] in its folder, which throws why it could not. */
    internal fun switchSymlinkWith(
        name: OsString,
        target: Path,
        moveIntoPlace: (folder: Level, staged: OsString, onto: OsString) -> Unit,
    ): EmptyResult<FileError> {
        target.refusedLinkTarget()?.let { return it }
        return named(name, makes = true) { session ->
            val path = root / name
            val planned = session.plannedEntry(name).getOrElse { return@named Err(it) }
            refusedTarget(planned, path, target)?.let { return@named Err(it) }
            val spot = session.walk(name, LastName.Entry, makeFolders = true, folderMode = folderMode)
                .getOrElse { return@named Err(it) }
            // Judged again where the walk landed, since a folder on the way may have changed after the plan.
            refusedTarget(spot.level.pathOf(spot.name), path, target)?.let { return@named Err(it) }
            val there = spot.level.typeOrError(spot.name, path).getOrElse { return@named Err(it) }
            there.linkSwitchRefusal(path)?.let { return@named Err(it) }
            val staged = spot.level
                .pathOf(spot.name)
                .stagedBeside(STAGED_LINK_SUFFIX, LongName.StagedLink, named = path)
                .getOrElse { return@named Err(it) }
            try {
                spot.level.createLink(staged.nameOrEmpty(), target)
            } catch (e: Exception) {
                return@named Err(writeFailed(path, e, at = FailedAt.Temp(staged)))
            }
            try {
                moveIntoPlace(spot.level, staged.nameOrEmpty(), spot.name)
            } catch (e: Exception) {
                spot.level.removeQuietly(staged.nameOrEmpty(), folder = false)
                return@named Err(writeFailed(path, e, at = FailedAt.Temp(staged)))
            }
            val _ = spot.level.sync()
            Ok(Unit)
        }
    }

    /**
     * Tries once for the lock [withLock] takes on the file [name], without waiting, and hands it over to hold until
     * [FileLock.close], as [tryLock] on a path does. The lock file and the missing folders on the way are made; a
     * symlink at [name] is replaced by a new lock file. A private writer makes the lock file `600`.
     *
     * @return the held lock; [FileError.LockBusy] with a `waited` of zero when another holder has it;
     *   [FileError.NotRegularFile] for a folder or anything else that is no file at [name]; [FileError.LockFailed] when
     *   it could not be attempted; [FileError.Unsupported] on a Node that takes no lock (no `node:ffi`, FFI denied,
     *   a CPU other than x64 or arm64, or a Windows host).
     */
    public fun tryLock(name: String): Result<FileLock, FileError> = refusedText(name) ?: tryLock(OsString(name))

    /** [tryLock] for a name [list] gave, which may not be text. */
    public fun tryLock(name: OsString): Result<FileLock, FileError> = tryLock(name, ::lockUnsupportedHere)

    /**
     * [tryLock] on a lock file for its owner alone, `600`, also below a shared writer: made so, or one already there
     * narrowed to it, so that no other user can hold the lock. For a kern module's own locks.
     */
    @InternalKernApi
    public fun tryLockOwnerOnly(name: String): Result<FileLock, FileError> =
        refusedText(name) ?: tryLock(OsString(name), ::lockUnsupportedHere, ownerOnly = true)

    /** [tryLock], with [lockUnsupported] telling whether this runtime takes a lock at all. */
    internal fun tryLock(
        name: OsString,
        lockUnsupported: (Path) -> FileError.Unsupported?,
        ownerOnly: Boolean = isPrivate,
    ): Result<FileLock, FileError> = named(name) { session ->
        lockUnsupported(root / name)?.let { return@named Err(it) }
        val spot = session.fileToOpen(name, replaceLink = true).getOrElse { return@named Err(it) }
        lockIn(spot, ::lockFailed, ownerOnly)
    }

    /** One try at the lock on the file at [spot], which is a regular file or nothing. */
    internal fun lockIn(
        spot: Spot,
        unopened: (lockFile: Path, failure: Exception) -> FileError,
        ownerOnly: Boolean = isPrivate,
    ): Result<FileLock, FileError> {
        val lockFile = spot.level.pathOf(spot.name)
        // The real path the lock file has, which is the gate a lock on the same file by its path takes too.
        return lockFile.attemptLock(gate = lockFile, unopened, ::shown) {
            spot.level.tryLock(spot.name, ownerOnlyFileMode(ownerOnly), LOCK_FILE_MODE)
        }
    }

    /**
     * Runs [block] holding the lock on the file [name], as [withLock] on a path does, waiting up to [wait] for another
     * holder. The lock file is made as [tryLock] makes it.
     *
     * ```kotlin
     * state.withLock(".sync.lock") { syncNow() }.onError { println("not synced: $it") }
     * ```
     *
     * @param block the work, which runs on the calling thread. A throw from this block is not caught, and is rethrown
     *   once the lock is released, also when it is cancelled.
     * @return what [block] returned; [FileError.LockBusy] when the lock was not free in time; or what [tryLock]
     *   answers.
     */
    @OptIn(InternalKernApi::class)
    public inline fun <T> withLock(
        name: String,
        wait: Duration = DEFAULT_LOCK_WAIT,
        block: () -> T,
    ): Result<T, FileError> = acquireLock(name, wait).map { held -> held.runThenRelease(block) }

    /** [withLock] for a name [list] gave, which may not be text. */
    @OptIn(InternalKernApi::class)
    public inline fun <T> withLock(
        name: OsString,
        wait: Duration = DEFAULT_LOCK_WAIT,
        block: () -> T,
    ): Result<T, FileError> = acquireLock(name, wait).map { held -> held.runThenRelease(block) }

    /** Takes the lock [withLock] holds on [name], waiting up to [wait] for another holder. */
    @PublishedApi
    internal fun acquireLock(
        name: String,
        wait: Duration,
    ): Result<FileLock, FileError> = refusedText(name) ?: acquireLock(OsString(name), wait)

    /** Takes the lock [withLock] holds on [name], waiting up to [wait] for another holder. */
    @OptIn(InternalKernApi::class)
    @PublishedApi
    internal fun acquireLock(
        name: OsString,
        wait: Duration,
    ): Result<FileLock, FileError> =
        retryWhileLockBusy(wait, pause = { sleepMillis(it.inWholeMilliseconds) }) { tryLock(name) }

    /**
     * A shared writer on the folder [name] below the root, made with the missing levels on the way as
     * [createDirectories] makes them, so `700` under a private writer. It keeps the boundary of the writer it was made
     * from, for a stage's child the stage: a link in it may lead up as far as that boundary, and no further. It holds
     * its root and that boundary open as its own, so close it on its own: closing this writer leaves it open.
     *
     * @return the writer, its [root] the folder's real path; [FileError.NotADirectory] when something else is there.
     */
    public fun writer(name: String): Result<Writer, FileError> =
        refusedText(name, makes = true) ?: writer(OsString(name))

    /** [writer] for a name [list] gave, which may not be text. */
    public fun writer(name: OsString): Result<Writer, FileError> = child(name, childRule = null)

    /**
     * A private writer on the folder [name] below the root, as [writer] makes it, but with the folder itself made `700`
     * and refused as [privateWriter] refuses one. The missing levels on the way are made as this writer makes folders.
     *
     * ```kotlin
     * data.privateWriter("accounts/alice/keys").getOrElse { return warn(it) }.use { keys ->
     *     keys.writeText("alice.pem", pem).onError { println("key not saved: $it") }
     * }
     * ```
     */
    public fun privateWriter(name: String): Result<Writer, FileError> =
        refusedText(name, makes = true) ?: privateWriter(OsString(name))

    /** [privateWriter] for a name [list] gave, which may not be text. */
    public fun privateWriter(name: OsString): Result<Writer, FileError> = child(name, rootRule ?: RootRule.Private)

    private fun child(
        name: OsString,
        childRule: RootRule?,
    ): Result<Writer, FileError> = named(name, makes = true) { session ->
        val rootMode = writerFolderMode(childRule.isPrivate || isPrivate)
        val folder = session.folder(name, makeFolders = true, folderMode, rootMode).getOrElse { return@named Err(it) }
        val pins = mutableListOf<FolderPin>()
        val made = try {
            pins += pinFolder(boundary, expected = boundaryKey)
            val held = pinFolder(folder.path, expected = folder.key()).also { pins += it }
            val writer = Writer(folder.path, boundary, childRule, held.key, boundaryKey, pins, placedBoundary)
            writer.refusedRoot(folder, asked = root / name)?.let { Err(it) } ?: Ok(writer)
        } catch (_: LevelMoved) {
            Err(FileError.FolderReplaced(root))
        } catch (e: Exception) {
            Err(inaccessible(folder.path, e))
        }
        if (made is Result.Error) pins.forEach { it.close() }
        made
    }

    /** `Ok` while the root is still the folder this writer was made for, as every call checks first. */
    internal fun checkRoot(): EmptyResult<FileError> = inSession(root) { Ok(Unit) }

    /** Whether the root is proved to be another folder by now; a check that cannot tell has not proved it. */
    internal fun rootReplaced(): Boolean = (checkRoot() as? Result.Error)?.error is FileError.FolderReplaced

    /**
     * What a write that failed with [error] answers: a file it could not put back first, else what it left is in the
     * folder the root went to, if it moved.
     */
    internal fun failedWrite(error: FileError): FileError = restoreFailedOr(error as? FileError.RestoreFailed) {
        if (rootReplaced()) FileError.FolderReplaced(root) else error
    }

    /**
     * Whether the folder at this level's path is proved to be another than the one whose key was [begunIn]: a key read
     * that differs, or no folder there. A lookup that fails proves nothing.
     */
    private fun PathLevel.provedOtherThan(begunIn: Any?): Boolean {
        if (begunIn != null) key()?.let { return it != begunIn }
        return try {
            ownFileTypeAt(path) != FileType.Directory
        } catch (_: Exception) {
            false
        }
    }

    /** What is at [name] itself, a link being [FileType.Symlink], or null when nothing is there or on the way to it. */
    internal fun typeAt(name: OsString): Result<FileType?, FileError> = named(name) { session ->
        when (val walked = session.walk(name, LastName.Entry, makeFolders = false)) {
            is Result.Success -> walked.value.level.typeOrError(walked.value.name, root / name)
            is Result.Error -> if (walked.error is FileError.NotFound) Ok(null) else walked
        }
    }

    /**
     * Writes [name] as [writeBytes] describes, [content] putting what goes in, [kept] carried over from a copy, or else
     * [modifiedAt] given to the new file, and [permissions] in place of the ones it would get when not null.
     */
    private fun write(
        name: OsString,
        inPlace: Boolean,
        executable: Boolean,
        replaceLink: Boolean,
        kept: KeptAttributes?,
        modifiedAt: Instant?,
        permissions: Int? = null,
        content: (Sink) -> Unit,
    ): Result<Written, FileError> = named(name, makes = true) { session ->
        val written = beginWrite(session, name, inPlace, executable, replaceLink, kept, modifiedAt, permissions)
            .flatMap { it.put(content) }
        if (written is Result.Error) Err(failedWrite(written.error)) else written
    }

    /**
     * Begins writing [name] in [session], as [write] describes, for its content to be put in and the write finished
     * while [session] is still open; why it could not begin.
     */
    internal fun beginWrite(
        session: WriterSession,
        name: OsString,
        inPlace: Boolean,
        executable: Boolean,
        replaceLink: Boolean,
        kept: KeptAttributes?,
        modifiedAt: Instant?,
        permissions: Int? = null,
    ): Result<OpenWrite, FileError> {
        val spot = session.walk(name, LastName.Entry, makeFolders = true, folderMode = folderMode)
            .getOrElse { return Err(it) }
        val folder = spot.level
        // Reached by path, the walk may have gone into a root swapped in since the session checked it.
        if (folder is PathLevel && rootReplaced()) return Err(FileError.FolderReplaced(root))
        // And the folder may be swapped for another by the time a write is undone, which is then left be.
        val begunIn = if (folder is PathLevel) folder.key() else null
        val path = root / name
        val there = spot.level.typeOrError(spot.name, path).getOrElse { return Err(it) }
        refusedAtName(there, path, replaceLink)?.let { return Err(it) }
        val pending = spot.level.pendingBackup(spot.name, path) { path.linkToCopies(followsName = false) }
        pending?.let { return Err(it) }
        val existed = there == FileType.Regular
        val plan = WritePlan(
            path = path,
            folder = spot.level,
            name = spot.name,
            mode = WriteMode.Replace,
            ownerOnly = isPrivate,
            keptPermissions = kept?.permissions?.and(SHARED_FOLDER_MODE),
            executable = executable,
            modified = modifiedTimeFor(modifiedAt, kept),
            newFileMode = SHARED_FILE_MODE,
            canUndo = if (folder is PathLevel) ({ !folder.provedOtherThan(begunIn) }) else ({ true }),
            givenPermissions = permissions,
        )
        return if (inPlace && there != FileType.Symlink) {
            if (existed) path.partialBackupTooLong(spot.level.pathOf(spot.name))?.let { return it }
            plan.beginInPlace(existed)
        } else {
            plan.beginByRename(existed)
        }
    }

    /** Opens the file [name] as [readText] reads it, and hands it to [use] with the path it was asked by. */
    private fun <T> read(
        name: OsString,
        trusted: Boolean,
        streams: Boolean = false,
        use: (path: Path, opened: FileSource) -> Result<T, FileError>,
    ): Result<T, FileError> = named(name) { session ->
        val checked = trusted || isPrivate
        val spot = session.walk(name, LastName.Followed, makeFolders = false, trusted = checked)
            .getOrElse { return@named Err(it) }
        val path = root / name
        val named = spot.level.pathOf(spot.name)
        val opened = path.openChecked(accept = null, trusted, streams, private = isPrivate, named = named) {
            try {
                Ok(spot.level.openSource(spot.name, streams))
            } catch (e: NotRegularFileFailure) {
                Err(FileError.NotRegularFile(path, e.type))
            } catch (e: Exception) {
                Err(e.lookUpError(path))
            }
        }
        opened.flatMap { use(path, it) }
    }

    /**
     * [FileError.InvalidRelativePath] when [name] is no relative path below the root, or null. A leftover's name
     * passes, and so does [NameProblem.DriveRelative], as a call that only reads or removes what is there takes them.
     */
    private fun refused(name: OsString): Err<FileError>? = closedError() ?: name
        .relativePathProblem { _, each -> each.plainNameProblem() }
        ?.let { Err(shown(FileError.InvalidRelativePath(root, name, it))) }

    /**
     * [FileError.InvalidRelativePath] when half of a surrogate pair is the first problem [relativePathProblem] finds in
     * [name], judged as a call that [makes] an entry judges it, which the name's units never show; or null.
     */
    @PublishedApi
    internal fun refusedText(
        name: String,
        makes: Boolean = false,
    ): Err<FileError>? {
        val problem = if (makes) {
            name.relativePathProblem()
        } else {
            name.relativePathProblem { _, each -> each.plainNameProblem() }
        }
        val bad = problem as? RelativePathProblem.BadName
        val surrogate = bad?.takeIf { it.problem == NameProblem.UnpairedSurrogate } ?: return null
        return closedError() ?: Err(shown(FileError.InvalidRelativePath(root, OsString(name), surrogate)))
    }

    /** [refused], refusing the names it lets pass too, for a call that makes an entry at [name]. */
    internal fun refusedToMake(name: OsString): Err<FileError>? = closedError()
        ?: name.relativePathProblem()?.let { Err(shown(FileError.InvalidRelativePath(root, name, it))) }

    /** Runs [act] in the session [openNamedSession] opens for [name], as every call does first. */
    internal inline fun <T> named(
        name: OsString,
        makes: Boolean = false,
        act: (WriterSession) -> Result<T, FileError>,
    ): Result<T, FileError> = actIn(openNamedSession(name, makes), act)

    /**
     * The open [WriterSession] for a call on [name], once [name] passed [refused], or [refusedToMake] when the call
     * [makes] an entry there, and the root was found to be the folder this writer was made for; why not otherwise.
     */
    internal fun openNamedSession(
        name: OsString,
        makes: Boolean,
    ): Result<WriterSession, FileError> {
        (if (makes) refusedToMake(name) else refused(name))?.let { return it }
        return openSession(root / name).mapError(::shown)
    }

    /** [refusedToMake] for [name], unless a regular file is already there, which a call opening it does not make. */
    private fun WriterSession.refusedUnlessThere(name: OsString): Err<FileError>? {
        val refusal = refusedToMake(name) ?: return null
        val spot = walk(name, LastName.Entry, makeFolders = false).getOrNull() ?: return refusal
        return refusal.takeUnless { spot.level.typeOrError(spot.name, root / name).getOrNull() == FileType.Regular }
    }

    /**
     * The spot of the file [name] a call opens, or makes when it is missing, with the missing folders on the way: a
     * symlink there is removed when [replaceLink] says so, and anything else that is no regular file is refused.
     */
    private fun WriterSession.fileToOpen(
        name: OsString,
        replaceLink: Boolean,
    ): Result<Spot, FileError> {
        refusedUnlessThere(name)?.let { return it }
        val spot = walk(name, LastName.Entry, makeFolders = true, folderMode = folderMode).getOrElse { return Err(it) }
        replaceableFile(spot, root / name, replaceLink)?.let { return Err(it) }
        return Ok(spot)
    }

    /**
     * Runs [act] in a [WriterSession] on this writer's folders, once the root proved to be the one it was made for, for
     * a call given [asked].
     */
    internal inline fun <T> inSession(
        asked: Path,
        act: (WriterSession) -> Result<T, FileError>,
    ): Result<T, FileError> = actIn(openSession(asked).mapError(::shown), act)

    /** Runs [act] in [opened], closed after it, its error as [shown] names it; or why [opened] could not be had. */
    private inline fun <T> actIn(
        opened: Result<WriterSession, FileError>,
        act: (WriterSession) -> Result<T, FileError>,
    ): Result<T, FileError> {
        val done = opened.getOrElse { return Err(it) }.use(act)
        return if (done is Result.Error) Err(shown(done.error)) else done
    }

    /** [error] as this writer answers it: for a stage's writer, naming each path in the stage as it will be placed. */
    internal fun shown(error: FileError): FileError = placedBoundary?.let { error.placedAs(boundary, it) } ?: error

    /** [path] as this writer's errors name it, as [shown] names it. */
    internal fun shownPath(path: Path): Path = placedBoundary?.let { path.movedTo(boundary, it) } ?: path

    /**
     * The folders from the boundary down to the root, opened and checked against what this writer recorded, for a call
     * given [asked].
     */
    @OptIn(ExperimentalAtomicApi::class)
    internal fun openSession(asked: Path): Result<WriterSession, FileError> {
        if (closed.load()) return Err(FileError.Closed(root))
        val levels = mutableListOf<Level>()
        val failure = try {
            levels += openLevel(boundary)
            if (boundaryKey != null && levels.last().key() != boundaryKey) throw LevelMoved(boundary)
            for (name in root.namesBelowOrNull(boundary).orEmpty()) levels += levels.last().child(name)
            if (rootKey != null && levels.last().key() != rootKey) throw LevelMoved(root)
            refusedRoot(levels.last(), asked)
        } catch (_: LevelMoved) {
            FileError.FolderReplaced(root)
        } catch (e: Exception) {
            inaccessible(root, e)
        }
        val session = WriterSession(this, levels)
        if (failure == null) return Ok(session)
        session.close()
        return Err(failure)
    }

    /**
     * [FileError.Refused] for [level], this writer's root, when a private writer may not keep to it, for a call given
     * [asked]; or null.
     */
    internal fun refusedRoot(
        level: Level,
        asked: Path,
    ): FileError? = when (rootRule) {
        null -> null
        RootRule.Private -> level.info().unprivateAt(level.path, asked)
        RootRule.Trusted -> level.untrusted(asked)
    }

    /**
     * [FileError.Escapes] naming [path] when [target], for the link whose real path is [link], leads out of the
     * boundary by its names, [FileError.InvalidName] when it names that link itself, or null.
     */
    private fun refusedTarget(
        link: Path,
        path: Path,
        target: Path,
    ): FileError? {
        val leadsTo = linkedNamesBelow(boundary, link.folderOrNull() ?: link, target)
            ?: return FileError.Escapes(path, boundary, linkedPath(link, target).byNames())
        val itself = link.namesBelowOrNull(boundary)
        return if (leadsTo == itself) FileError.InvalidName(path, NameProblem.LinksToItself) else null
    }

    /**
     * The names of [path] below the root, joined by `/`, judged by the real path of the folder it is in, so a path
     * spelled through a link to a folder below the root is one; [FileError.Escapes] when it lies elsewhere.
     */
    internal fun namesBelowRoot(path: Path): Result<OsString, FileError> {
        val folder = path.folderOrNull() ?: path
        val realFolder = folder.canonicalPath().getOrNull()
        val lastName = path.components().lastOrNull()?.stepOrNull()
        val real = if (realFolder != null && path.folderOrNull() != null && lastName != null) {
            realFolder.entry(lastName)
        } else {
            path
        }
        // Through a missing folder, or with a last name `..`, the rest keeps a `..`, which can climb out of the root.
        val below = real.inOneForm().relativeToOrNull(root.inOneForm())
            ?.takeIf { Component.ParentDir !in it.components() }
            ?.writerName()
            ?.takeUnless { it.isEmpty() }
        if (below != null) return Ok(below)
        return Err(shown(FileError.Escapes(path, boundary, realFolder ?: folder)))
    }
}

/**
 * [restoreFailed], a file a write could not put back, when there is one, ahead of what [otherwise] answers about the
 * root: a damaged file outweighs the root having moved.
 */
internal inline fun restoreFailedOr(
    restoreFailed: FileError?,
    otherwise: () -> FileError,
): FileError = restoreFailed ?: otherwise()

/**
 * Removes the entry at [name] itself, a link to nothing or an empty [folder] included, unlike [deleteQuietly], and
 * passes over a failure.
 */
internal fun Level.removeQuietly(
    name: OsString,
    folder: Boolean,
) {
    try {
        remove(name, folder)
    } catch (_: Exception) {
        // A staged entry left behind is a leftover, found as one, and changes no outcome already decided.
    }
}

/** The mode a writer, private when [isPrivate], makes each folder with. */
private fun writerFolderMode(isPrivate: Boolean): Int = if (isPrivate) OWNER_ONLY_FOLDER else SHARED_FOLDER_MODE

/** [FileError.Refused] for this folder when someone else may change it, for a call given [asked]; or null. */
internal fun Level.untrusted(asked: Path): FileError? = info().untrustedAt(path, asked)

/** What is at [name] itself, null for nothing, or why it could not be looked up, naming [path]. */
internal fun Level.typeOrError(
    name: OsString,
    path: Path,
): Result<FileType?, FileError> = try {
    Ok(typeOf(name))
} catch (e: Exception) {
    Err(inaccessible(path, e))
}

/**
 * Makes way for a file at [spot], named [path]: a symlink there is removed when [replaceLink] says so, so the file is
 * made in its place, and anything else that is no regular file is [FileError.NotRegularFile]; null once the way is
 * clear.
 */
private fun replaceableFile(
    spot: Spot,
    path: Path,
    replaceLink: Boolean,
): FileError? {
    val there = spot.level.typeOrError(spot.name, path).getOrElse { return it }
    refusedAtName(there, path, replaceLink)?.let { return it }
    if (there != FileType.Symlink) return null
    return try {
        spot.level.remove(spot.name, folder = false)
        null
    } catch (e: Exception) {
        writeFailed(path, e)
    }
}

/**
 * [FileError.NotRegularFile] naming [path] for what is [there] at a name a file is about to take, unless it is nothing,
 * a regular file, or a symlink [replaceLink] lets go; null otherwise.
 */
private fun refusedAtName(
    there: FileType?,
    path: Path,
    replaceLink: Boolean,
): FileError? {
    val takes = there == null || there == FileType.Regular || there == FileType.Symlink && replaceLink
    return if (takes) null else FileError.NotRegularFile(path, checkNotNull(there))
}

/** [FileError.NotFound] naming [path] when this failure says nothing is there, otherwise [FileError.Inaccessible]. */
internal fun Exception.lookUpError(path: Path): FileError.LookupError =
    if (ioCause() == SystemCause.NotFound) FileError.NotFound(path) else inaccessible(path, this)

/** [FileError.NotFound] naming [path] when this failure says nothing was there, otherwise [FileError.WriteFailed]. */
internal fun Exception.removalError(path: Path): FileError =
    if (ioCause() == SystemCause.NotFound) FileError.NotFound(path) else writeFailed(path, this)
