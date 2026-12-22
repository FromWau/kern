package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.Component
import com.fromwau.kern.path.Flavour
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.entry
import com.fromwau.kern.path.hostFlavour
import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.flatMap
import com.fromwau.kern.result.fold
import com.fromwau.kern.result.getOrElse
import com.fromwau.kern.result.getOrNull
import com.fromwau.kern.result.map
import com.fromwau.kern.result.mapError
import com.fromwau.kern.result.onError
import com.fromwau.kern.text.InternalKernApi

/** Which symlinks below the root [walkTopDown] follows. */
public enum class Symlinks {
    /**
     * A link, to a folder or a file, that leads to a place inside the root is followed as [Anywhere] follows it. That
     * is judged by where the link finally ends, so `state/a -> ../state/b` in a walk of `state` is followed to `b`. A
     * link leading anywhere else is passed over as [WalkSkip.LeadsOutside], so the walk never reads outside the
     * root's real folder. The default.
     */
    Inside,

    /** No link is followed: each one, whatever it leads to, is passed over as [WalkSkip.Link]. */
    NoLinks,

    /**
     * Every link is followed, wherever it leads. Each real folder is walked once, one inside the root under its own
     * path: a link pointing back up cannot repeat a tree, and a link `a` to a folder `c` beside it is passed over once
     * `c`'s files are walked as `c/x`, though `a` sorts first. A folder outside the root is walked under the link.
     */
    Anywhere,

    /**
     * No link is followed: each one, whatever it leads to, is yielded as a [WalkEntry.Link] holding its target as
     * written, so a backup can make the link again. [mirrorTo] recreates each one in its destination.
     */
    AsLinks,
}

/**
 * Whether this path is itself a symlink, without following it, so a link whose target is missing is one too.
 * Nothing at the path, not even a link, is [FileError.NotFound].
 */
public fun Path.isSymlink(): Result<Boolean, FileError> {
    refusedPath()?.let { return it }
    // Anything at the path that is not a link reads the same followed or not.
    return if (isLinkAsNamed()) Ok(true) else metadata().map { false }
}

/**
 * What this symlink holds, as it was written and without resolving it, so a relative target stays relative to the
 * link's folder.
 *
 * @return the target; [FileError.NotASymlink] naming what is there instead when this path is no symlink,
 *   [FileError.NotFound] when nothing is, or [FileError.Inaccessible] when it may not be looked up or read. On
 *   Windows native a junction reads as a link too, another kind of link, such as a WSL one, is
 *   [FileError.Inaccessible], and a deduplicated file or, untested, a cloud placeholder is no link.
 */
public fun Path.readSymlink(): Result<Path, FileError> = readSymlinkWith(::readLink)

/** [readSymlink], with the link's content read by [read], which throws why it cannot be read. */
internal fun Path.readSymlinkWith(read: (Path) -> Path): Result<Path, FileError> {
    refusedPath()?.let { return it }
    if (!isLinkAsNamed()) return notASymlink()
    return try {
        Ok(read(this))
    } catch (e: Exception) {
        afterFailedLinkRead(e).flatMap { Err(FileError.NotASymlink(this, it.type)) }
    }
}

/**
 * What is at this path itself, looked at with [ownInfo] after reading it as a symlink failed with [failure]: only that
 * look tells a link that went away, or was replaced, from one that cannot be read. A link still there is
 * [FileError.Inaccessible] for [failure].
 */
internal fun Path.afterFailedLinkRead(
    failure: Exception,
    ownInfo: (Path) -> Result<FileInfo, FileError.LookupError> = SystemLookups::ownInfo,
): Result<FileInfo, FileError.LookupError> {
    val now = ownInfo(this)
    if (now is Result.Success && now.value.type == FileType.Symlink) return Err(inaccessible(this, failure))
    return now
}

/** What is at this path, which is no symlink, as [FileError.NotASymlink], or why it cannot be looked up. */
private fun Path.notASymlink(): Result<Nothing, FileError> =
    metadata().flatMap { Err(FileError.NotASymlink(this, typeOf(it))) }

/**
 * Makes this path a symlink to [target]: a relative [target] is read from this path's folder whenever the link is
 * followed, and a [target] that does not exist is allowed. [target] is stored as given, except on Windows, which
 * stores each `/` as `\`, so `sub/b.txt` reads back as `sub\b.txt`. Windows native, and Node on Windows with
 * `node:ffi`, also store an absolute [target] of 260 units or more behind `\\?\`, and read it back so; one rooted on
 * no drive, such as `\name`, that long once the drive of the link is put before it is stored so on that drive. On
 * Windows a drive-relative [target] such as `C:notes.txt` is refused, since Windows would store it as absolute.
 *
 * ```kotlin
 * (dirs.data / "current").createSymlink(Path("release-42")).onError { println("no current release: $it") }
 * ```
 *
 * @return [FileError.AlreadyExists] for anything already at this path, which is never replaced;
 *   [FileError.InvalidName] with [NameProblem.DriveRelative] for a drive-relative [target] on Windows, and with
 *   [NameProblem.NotUtf8] for a [target] that is not UTF-8 on Node on Windows without `node:ffi`, whose `symlinkSync`
 *   would store it changed;
 *   [FileError.WriteFailed] with the platform's cause when the link could not be made otherwise, such as for a missing
 *   folder to make it in, which is not created and is the cause [SystemCause.NotFound], as it is for a path ending in
 *   a separator where no folder is; or [FileError.Inaccessible] when a path ending in one cannot be looked up. On
 *   Windows a link needs Developer Mode or the right to make links. Node's WASI, which is untested, makes a link only
 *   to a relative [target] that does not start with `..`: it refuses an absolute one, and one starting with `..`
 *   wherever the link is, as [FileError.WriteFailed] with the cause [SystemCause.Denied].
 */
@OptIn(InternalKernApi::class)
public fun Path.createSymlink(target: Path): EmptyResult<FileError> {
    refusedPath()?.let { return it }
    target.refusedLinkTarget()?.let { return it }
    if (hasTrailingSeparator) return Err(refusedLinkAsFolderName())
    val failure = createLink(this, target) ?: return Ok(Unit)
    // Asked of what is there rather than of the failure, whose cause the platform may not type.
    return Err(alreadyExistsOr { writeFailed(this, failure) })
}

/**
 * Points the symlink at this path at [target] in one step, so a reader following it finds the old target or the new
 * and never no link. A new link holding [target] is made beside this one as `.<name>.<id>.link` and moved onto this
 * path, which replaces a link as a link, also when [target] does not exist yet. Where Windows native refuses to
 * rename onto a link to a folder, the old link is removed first, and for that moment nothing is at this path; a
 * rename that then fails puts the old link back, a junction as a junction. Node on Windows with `node:ffi` does the
 * same, moving the old link aside to a `.<name>.<id>.link` beside this one rather than removing it. Only a link is
 * replaced: anything else at this path is refused before the new link is made. With nothing at this path, the link
 * is made there, and the missing folders on the way are created as [createDirectories] makes them.
 *
 * ```kotlin
 * (dirs.data / "current").switchSymlinkTo(Path("release-43")).onError { println("still on the old release: $it") }
 * ```
 *
 * A switch cut short by a killed process leaves the new link beside this one, which [leftovers] finds as a
 * [Leftover.StagedLink]; one that fails otherwise removes it again.
 *
 * @param target what the link holds, stored as given: a relative [target] is read from this path's folder.
 * @return `Ok` once the link holds [target]; [FileError.NotRegularFile] naming this path for a folder at it, and
 *   [FileError.AlreadyExists] for a regular file or anything else there that is no link; [FileError.NameTooLong]
 *   naming [LongName.StagedLink] when this path's name is too long for the new link's, more than
 *   [MAX_STAGED_NAME_BYTES]; what creating the folders or [createSymlink] answers; or [FileError.WriteFailed] naming
 *   this path, with the new link as its [FailedAt.Temp], when the new link could not be moved into place; or
 *   [FileError.RestoreFailed] naming this path when Windows removed the old link, the move failed, and the old link
 *   could not be put back, so nothing is at this path.
 */
public fun Path.switchSymlinkTo(target: Path): EmptyResult<FileError> = switchSymlinkWith(target, ::moveLink)

/** [switchSymlinkTo], with the new link put in place by [moveLink], which answers why it could not, or null. */
internal fun Path.switchSymlinkWith(
    target: Path,
    moveLink: (link: Path, onto: Path) -> Exception?,
): EmptyResult<FileError> {
    refusedPath()?.let { return it }
    target.refusedLinkTarget()?.let { return it }
    val staged = stagedBeside(STAGED_LINK_SUFFIX, LongName.StagedLink).getOrElse { return Err(it) }
    notALinkHere()?.let { return it }
    if (hasTrailingSeparator) return Err(refusedAsFolderName())
    val created = folderOrNull()?.let { makeFolders(it) }
    if (created is Result.Error) return created
    staged.createSymlink(target).onError { return Err(it) }
    val failure = moveLink(staged, this) ?: return Ok(Unit)
    val _ = staged.delete()
    return Err(writeFailed(this, failure, at = FailedAt.Temp(staged)))
}

/**
 * [refusedName] for this symlink target, or [NameProblem.DriveRelative] for one such as `C:notes.txt` on Windows, which
 * would store another target than the one given.
 */
internal fun Path.refusedLinkTarget(): Err<FileError.LookupError>? {
    refusedName()?.let { return it }
    val driveRelative = hostFlavour == Flavour.Windows && isDriveRelativeShaped()
    return if (driveRelative) Err(FileError.InvalidName(this, NameProblem.DriveRelative)) else null
}

/** Whether this path reads as one relative to a drive's current folder on Windows, such as `C:notes.txt`. */
internal fun Path.isDriveRelativeShaped(): Boolean {
    val text = toString()
    val drive = text.length >= 2 && text[0].isLetter() && text[1] == ':'
    val rooted = text.getOrNull(2).let { it == '/' || it == '\\' }
    return drive && !rooted
}

/**
 * [linkSwitchRefusal] for what is at this path, read without following a link. Null for a path that cannot be looked
 * up, which the switch's next steps then answer for.
 */
private fun Path.notALinkHere(): Err<FileError>? =
    fileType(followLinks = false).getOrNull().linkSwitchRefusal(this)?.let(::Err)

/**
 * What a link switch answers for this, found at [path], when it is no link: [FileError.NotRegularFile] for a folder,
 * which a link is never moved onto, and [FileError.AlreadyExists] for anything else. Null for a link and for nothing.
 */
internal fun FileType?.linkSwitchRefusal(path: Path): FileError? = when (this) {
    null, FileType.Symlink -> null
    FileType.Directory -> FileError.NotRegularFile(path, FileType.Directory)
    else -> FileError.AlreadyExists(path, this)
}

/**
 * [FileError.AlreadyExists] for this path, with what is there read without following a link, or [FileType.Other]
 * when it can no longer be looked up; for kern's modules that make something without replacing what is there.
 */
@InternalKernApi
public fun Path.alreadyExists(): FileError.AlreadyExists =
    FileError.AlreadyExists(this, fileType(followLinks = false).getOrNull() ?: FileType.Other)

/** [FileError.AlreadyExists] when anything is at this path, a link to nothing included, else [otherwise]. */
internal inline fun Path.alreadyExistsOr(otherwise: () -> FileError): FileError =
    when (val there = fileType(followLinks = false)) {
        is Result.Success -> FileError.AlreadyExists(this, there.value)
        is Result.Error -> otherwise()
    }

/**
 * Why no link is made at this path, which ends in a separator and so names a folder: the folder there, or why it cannot
 * be looked up. Where no folder is, nothing is at this path, so the cause is NotFound also for the name of a file or a
 * link to one, for which Linux answers EEXIST.
 */
private fun Path.refusedLinkAsFolderName(): FileError = metadata().fold(
    onSuccess = { FileError.AlreadyExists(this, typeOf(it)) },
    onError = { if (it is FileError.NotFound) FileError.WriteFailed(this, SystemCause.NotFound, null) else it },
)

/** Makes [path] a symlink holding [target] as given, without replacing anything; null, or the failure that kept it. */
internal expect fun createLink(
    path: Path,
    target: Path,
): Exception?

/**
 * Makes [path] a second name for the file at [target], a hard link, without replacing anything; null, or the failure
 * that kept it, typed by its cause. For kern's modules that need a hard link on a platform they cannot reach directly.
 */
@InternalKernApi
public expect fun createHardLink(
    path: Path,
    target: Path,
): Exception?

/** Whether [path] is itself a symlink, rather than what it points at. */
internal expect fun isSymlink(path: Path): Boolean

/** [isSymlink] of this path, and false for one ending in a separator, which names the folder a link leads to. */
internal fun Path.isLinkAsNamed(): Boolean = !hasTrailingSeparator && isSymlink(this)

/** What the symlink [path] holds, as written, throwing why it cannot be read, such as it being no symlink. */
internal expect fun readLinkTarget(path: Path): OsString

/** [readLinkTarget] as a path, which drops a trailing slash. */
internal fun readLink(path: Path): Path = Path(readLinkTarget(path))

/**
 * A last `.` for a link [target], as written, that ends in a slash or in `/.`, which only a folder answers; nothing for
 * any other. Resolving a link a name at a time needs it, since a path drops both.
 */
internal fun folderOnlyEnd(
    target: OsString,
    flavour: Flavour = hostFlavour,
): List<OsString> {
    val folderOnly = target.endsInSeparator(flavour) || target.endsWithText("/.") ||
        flavour == Flavour.Windows && target.endsWithText("\\.")
    return if (folderOnly) listOf(CURRENT_DIR) else emptyList()
}

/** Whether this link target, as written, ends in a separator of [flavour]: `/`, and on Windows `\` too. */
internal fun OsString.endsInSeparator(flavour: Flavour = hostFlavour): Boolean =
    endsWithText("/") || flavour == Flavour.Windows && endsWithText("\\")

/**
 * The root a link's [target] is read from, for a link reached while reading names from [root]: the target's own root
 * when it is absolute, [root] for a target that starts at a root alone, as `\x` on Windows, or none; null for a target
 * read from a drive's working directory, as `C:x`, which no name read so far leads to.
 */
internal fun rootAfterLink(
    root: Path,
    target: Path,
): Path? = when {
    target.isAbsolute -> target.root()
    target.hasRoot || target.startsInWorkingDirectory -> root
    else -> null
}

/**
 * The folder the names of a link's [target] are read from, for a link in [folder]: a root when [target] starts at one,
 * [folder] otherwise; null where [rootAfterLink] knows none.
 */
internal fun folderAfterLink(
    folder: Path,
    target: Path,
): Path? = rootAfterLink(folder.root(), target)?.let { root -> if (target.hasRoot) root else folder }

/** Where [target], as the link at [link] holds it, leads: a relative [target] is read from the link's folder. */
internal fun linkedPath(
    link: Path,
    target: Path,
): Path = if (target.isAbsolute) target else link.folderOrNull()?.let { it / target } ?: target

/** Where the links starting at this path lead, the last path of its [linkChain], or null when the chain goes round. */
@OptIn(InternalKernApi::class)
internal fun Path.linkChainEnd(): Path? = linkChain()?.last()

/**
 * Every path the links starting at this path pass through, in order: this path, each link's target joined to the
 * link's folder, and last the first path in the chain that is no symlink, or that cannot be read as one. Null when the
 * chain goes round, which it does once it holds more than 40 links, as many as Linux follows in one lookup. For kern's
 * modules that watch where a link leads.
 */
@InternalKernApi
public fun Path.linkChain(): List<Path>? {
    val chain = mutableListOf(this)
    repeat(LINKS_FOLLOWED + 1) {
        val current = chain.last()
        // Checked first: reading a plain file as a link throws, and an idle watch walks this chain on every check.
        if (unsupportedHere(current) != null || !current.isLinkAsNamed()) return chain
        val next = try {
            readLink(current)
        } catch (_: Exception) {
            return chain
        }
        chain += linkedPath(current, next)
    }
    return null
}

/**
 * Whether looking this path up follows more than [LINKS_FOLLOWED] symlinks, at its last name and in the folders above
 * it, as a loop does. Each link is read and followed here, so the answer needs no cause from the platform.
 */
internal fun Path.linksGoRound(): Boolean = linksOnTheWay() == null

/**
 * Every symlink looking this path up follows, at its last name and in the folders above it, in order, each spelled from
 * folders that are no links. Null when they go round, past [LINKS_FOLLOWED] links, and empty for a relative path when
 * the working directory cannot be had, and where fs answers [FileError.Unsupported]. For kern's modules that watch
 * where a path leads.
 */
@InternalKernApi
public fun Path.linksOnTheWay(): List<Path>? {
    if (unsupportedHere(this) != null) return emptyList()
    val start = try {
        fromWorkingDirectory()
    } catch (_: Exception) {
        return emptyList()
    }
    val names = ArrayDeque(start.steps())
    var current = start.root()
    val links = mutableListOf<Path>()
    while (names.isNotEmpty()) {
        val next = current.entry(names.removeFirst())
        // Nothing in current is a link, so a read of next that fails means next is no link, or not there.
        val target = try {
            readLink(next)
        } catch (_: Exception) {
            current = next
            continue
        }
        links += next
        if (links.size > LINKS_FOLLOWED) return null
        // Nothing here knows the working directory of a drive, which `C:x` is read from, so the way ends at this link.
        current = folderAfterLink(current, target) ?: return links
        names.addAll(0, target.steps())
    }
    return links
}

/**
 * Why looking this path up fails as Windows follows its symlinks, read by kern's own link reading: [SystemCause.Loop]
 * when the links go round, past [LINKS_FOLLOWED], and [SystemCause.LinkAboveRoot] when a link's target climbs with
 * `..` above the root of its drive; null for neither. Windows takes the asked path's `..`s by name before the lookup,
 * and joins each link's target to the link's folder by name, so this does too.
 */
internal fun Path.windowsLinkFailure(): SystemCause? {
    val start = try {
        fromWorkingDirectory().byNames()
    } catch (_: Exception) {
        return null
    }
    var root = start.root()
    val pending = ArrayDeque(start.steps())
    val names = mutableListOf<OsString>()
    var followed = 0
    while (pending.isNotEmpty()) {
        val name = pending.removeFirst()
        val target = try {
            readLink(names.fold(root) { path, step -> path.entry(step) }.entry(name))
        } catch (_: Exception) {
            names += name
            continue
        }
        if (++followed > LINKS_FOLLOWED) return SystemCause.Loop
        root = rootAfterLink(root, target) ?: return null
        if (target.hasRoot) names.clear()
        for (step in target.steps()) {
            when (step) {
                CURRENT_DIR -> Unit
                PARENT_DIR -> names.removeLastOrNull() ?: return SystemCause.LinkAboveRoot
                else -> names += step
            }
        }
        // The joined name is looked up again from the root, any link in it followed in turn.
        pending.addAll(0, names)
        names.clear()
    }
    return null
}

/** As many links as Linux follows in one lookup. */
internal const val LINKS_FOLLOWED = 40

/** Removes the symlink [path] itself, whatever it points at. Null when it is gone, or the failure that kept it. */
internal expect fun deleteLink(path: Path): Exception?

/**
 * Moves the symlink [path] itself to [target] in one step, whatever it points at, replacing a file or link at
 * [target]; on Windows a link to a folder at [target] is removed or moved aside first. Null once moved, or the
 * failure that kept it.
 */
internal expect fun moveLink(
    path: Path,
    target: Path,
): Exception?

/**
 * The absolute path of what this path reaches, with every symlink on the way resolved, so two spellings of one
 * file or folder give one answer. A `..` after a link is the folder above the link's target, as Linux takes it, also
 * on Windows and WASI, whose own calls take `link/..` away by name. A link whose target climbs with `..` above the
 * root of the file system stays at the root on Linux, macOS and WASI; Windows refuses to follow it, so there it is
 * [FileError.Inaccessible] with [SystemCause.LinkAboveRoot].
 *
 * @return the resolved path; [FileError.NotFound] when nothing is there, or [FileError.Inaccessible] when it may
 *   not be looked up.
 */
public fun Path.realPath(): Result<Path, FileError.LookupError> = realPath(dotDotByName = systemTakesDotDotByName)

/**
 * [realPath], with [dotDotByName] and [systemReads] as [canonicalPath] takes them: where the system takes `..` by name,
 * each `..` is taken as Linux takes it first, so `link/..` is the folder above the link's target.
 */
internal fun Path.realPath(
    dotDotByName: Boolean,
    systemReads: (Path) -> Path = { it },
): Result<Path, FileError.LookupError> {
    if (dotDotByName && Component.ParentDir in components()) {
        // Linux names the asked path in an error, not the one with each `..` taken away.
        return canonicalPath(dotDotByName, systemReads)
            .flatMap { linuxOrder -> linuxOrder.realPath(dotDotByName, systemReads) }
            .mapError { error ->
                when (error) {
                    is FileError.NotFound -> FileError.NotFound(this)
                    is FileError.Inaccessible -> error.copy(path = this)
                    else -> error
                }
            }
    }
    return systemReads(this).metadata().flatMap {
        try {
            Ok(realPath(systemReads(this)))
        } catch (e: Exception) {
            inaccessibleUnlessGone(e)
        }
    }
}

/**
 * The absolute path this path names, as [realPath] gives it, also when its last parts do not exist yet: the longest
 * part that exists is resolved, links followed, and the missing rest is appended by name, without `.` and with each
 * `..` taking back the name before it. That `..` is applied by name only, since nothing it follows exists to resolve.
 * A symlink whose target is missing is followed to that target, as `realpath -m` does, so the answer is the same
 * before and after the target is made. A relative path is taken from the working directory. Nothing is created.
 *
 * ```kotlin
 * Path("~/notes/../todo.txt").expandTilde(home).canonicalPath()   // /home/me/todo.txt, whether or not it exists
 * ```
 *
 * @return the absolute path; [FileError.NotFound] for an empty path, or for a missing rest below a regular file, as a
 *   lookup of such a path answers; [FileError.Inaccessible] for a part that may not be looked up, or a symlink loop.
 */
public fun Path.canonicalPath(): Result<Path, FileError.LookupError> =
    canonicalPath(dotDotByName = systemTakesDotDotByName)

/**
 * [canonicalPath], where [dotDotByName] says the system takes `a/..` away by name before it looks `a` up, as Win32
 * does, so each `..` is taken here once the name before it is resolved; [systemReads] gives the path a lookup reads.
 */
internal fun Path.canonicalPath(
    dotDotByName: Boolean,
    systemReads: (Path) -> Path = { it },
): Result<Path, FileError.LookupError> {
    refusedPath()?.let { return it }
    val absolute = try {
        fromWorkingDirectory()
    } catch (e: Exception) {
        return Err(inaccessible(Path("."), e))
    }
    return Canonical(asked = this, dotDotByName, systemReads).of(absolute)
}

/** [Path.canonicalPath] of [asked], whose failures name it, with the links followed counted across every `..`. */
private class Canonical(
    private val asked: Path,
    private val dotDotByName: Boolean,
    private val systemReads: (Path) -> Path,
) {
    private var followed = 0

    /** The canonical path of [absolute]. */
    fun of(absolute: Path): Result<Path, FileError.LookupError> {
        val missing = ArrayDeque<OsString>()
        var level = absolute
        while (true) {
            if (dotDotByName && Component.ParentDir in level.components()) {
                level = firstDotDotTaken(level).getOrElse { return Err(it) }
                continue
            }
            when (val looked = systemReads(level).metadata()) {
                is Result.Success -> {
                    if (missing.isNotEmpty() && looked.value.type != FileType.Directory) {
                        return Err(FileError.NotFound(asked))
                    }
                    return systemReads(level).realPath().map { real ->
                        missing.fold(real) { path, name -> path.entry(name) }.byNames()
                    }
                }
                is Result.Error -> if (looked.error !is FileError.NotFound) return looked
            }
            if (systemReads(level).isLinkAsNamed()) {
                if (++followed > LINKS_FOLLOWED) return Err(FileError.Inaccessible(asked, SystemCause.Loop, null))
                val target = try {
                    readLink(systemReads(level))
                } catch (e: Exception) {
                    return level.inaccessibleUnlessGone(e)
                }
                val from = if (target.isAbsolute) target else level.folderOrDot() / target
                level = missing.fold(from) { path, name -> path.entry(name) }
                missing.clear()
                continue
            }
            level.components().lastOrNull()?.stepOrNull()?.let(missing::addFirst)
            // A root that is missing leaves nothing that exists to start from.
            level = level.folderOrNull() ?: return Err(FileError.NotFound(asked))
        }
    }

    /**
     * [level] with its first `..` taken, as Linux takes it: from the canonical path of the names before it, so a link
     * there is followed first, and [FileError.NotFound] when that is a file.
     */
    private fun firstDotDotTaken(level: Path): Result<Path, FileError.LookupError> {
        val dotDot = level.components().indexOf(Component.ParentDir)
        val before = level.ancestors().first { it.components().size == dotDot }
        val head = of(before).getOrElse { return Err(it) }
        val type = systemReads(head).metadata().getOrNull()?.type
        if (type != null && type != FileType.Directory) return Err(FileError.NotFound(asked))
        val after = checkNotNull(level.relativeToOrNull(before)).steps().drop(1)
        return Ok(after.fold(head.folderOrNull() ?: head) { path, name -> path.entry(name) })
    }
}

/** This path, taken from the working directory when relative, throwing why the working directory cannot be had. */
internal fun Path.fromWorkingDirectory(): Path =
    if (isAbsolute) this else realPath(Path(".")) / this

/** Whether the system's own calls take `..` by name before any link is followed, as Win32 and WASI runtimes do. */
internal expect val systemTakesDotDotByName: Boolean

/**
 * Whether the system refuses to follow a link whose target climbs with `..` above the root of its drive, as Windows
 * does, where Linux, macOS and WASI runtimes stay at the root.
 */
internal expect val linkAboveRootRefused: Boolean

/**
 * The cause kern's own link reading finds for a lookup of this path that failed without one: [windowsLinkFailure]
 * where [linkAboveRootRefused], else [SystemCause.Loop] when the links go round; null for none.
 */
internal fun Path.linkFailure(): SystemCause? = when {
    linkAboveRootRefused -> windowsLinkFailure()
    linksGoRound() -> SystemCause.Loop
    else -> null
}

/** One absolute name for what [path] reaches with every link on the way followed, throwing why it cannot be had. */
internal expect fun realPath(path: Path): Path

/** [realPath], or null when it cannot be had. */
internal fun realPathOrNull(path: Path): Path? = try {
    realPath(path)
} catch (_: Exception) {
    null
}

/** One spelling of this path, so the same file reached through a link and named directly compare equal. */
internal fun Path.oneName(): Path = (realPathOrNull(this) ?: this).inOneForm()

/** A folder's real path, its names split once for every link resolved from it. */
internal class RealFolder(
    val path: Path,
) {
    val names: List<OsString> by lazy(LazyThreadSafetyMode.NONE) { path.steps() }
}

/** Where a link resolved to, [path], and what is there, [info], read without following anything. */
internal class Resolved(
    val path: Path,
    val info: FileInfo,
)

/**
 * Where [link], a symlink in [folder], resolves to, as [realPath] resolves it but without resolving the folder again.
 * It is worked out one name of the target at a time from [folder]'s real path, which holds no link. Null wherever it
 * cannot tell, such as a name that is not there, or a `..` above the root where [linkAboveRootRefused], which
 * [realPath] answers instead.
 */
internal fun resolvedFrom(
    folder: RealFolder,
    link: Path,
): Resolved? {
    if (!folder.path.isAbsolute) return null
    val names = folder.names.toMutableList()
    val pending = ArrayDeque<OsString>()
    var followed = 0
    var root = folder.path.root()
    fun pathOf(names: List<OsString>) = names.fold(root) { path, name -> path.entry(name) }
    fun follow(at: Path): Boolean {
        if (++followed > LINKS_FOLLOWED) return false
        val target = readLinkTarget(at)
        if (target.isEmpty()) return false
        val targetPath = Path(target)
        root = rootAfterLink(root, targetPath) ?: return false
        if (targetPath.hasRoot) names.clear()
        pending.addAll(0, targetPath.steps() + folderOnlyEnd(target))
        return true
    }
    // The last name's lookup, kept so what is there is not looked up again.
    var last: FileInfo? = null
    return try {
        // Read where the folder really is, not through the walked path, which a link on the way may have left.
        if (!follow(pathOf(names + link.nameOrEmpty()))) return null
        while (pending.isNotEmpty()) {
            val name = pending.removeFirst()
            if (name.isDotName()) {
                if (name == PARENT_DIR && names.removeLastOrNull() == null && linkAboveRootRefused) return null
                last = null
                continue
            }
            val at = pathOf(names + name)
            val found = if (pending.isEmpty()) ownFileInfoAt(at) else null
            last = null
            when (found?.type ?: ownFileTypeAt(at)) {
                FileType.Symlink -> if (!follow(at)) return null
                null -> return null
                FileType.Directory -> names += name
                // Only the last name may be no folder, as realPath refuses one with names after it.
                else -> if (pending.isEmpty()) names += name else return null
            }
            if (found?.type != FileType.Symlink) last = found
        }
        val path = pathOf(names)
        Resolved(path, last ?: ownFileInfoAt(path))
    } catch (_: Exception) {
        null
    }
}

/**
 * A path Windows read back, such as a final path or a link target, as Rust's `std` hands it on: a verbatim
 * `\\?\C:\x` reads `C:\x` and `\\?\UNC\server\share\x` reads `\\server\share\x`, where the path is shorter than 260
 * units with its NUL and [fullPathOf], `GetFullPathNameW`, reads the plain spelling back unchanged; any other path,
 * a relative link target among them, is kept as read, `\` and `/` alike.
 */
internal fun userSpelling(
    windows: String,
    fullPathOf: (String) -> String?,
): String = if (windows.length + 1 > LEGACY_MAX_PATH) windows else plainSpelling(windows, fullPathOf)

/**
 * [windows] without its verbatim prefix, as [userSpelling] takes it away but whatever the length, as the JVM and
 * Node.js spell a real path. It stays only where the plain spelling names another file, as for a name ending in a dot.
 */
internal fun plainSpelling(
    windows: String,
    fullPathOf: (String) -> String?,
): String {
    val plain = when {
        windows.startsWith(VERBATIM_UNC_PREFIX) -> "\\\\" + windows.removePrefix(VERBATIM_UNC_PREFIX)
        windows.startsWith(VERBATIM_PREFIX) && windows.isVerbatimDriveRoot() -> windows.removePrefix(VERBATIM_PREFIX)
        else -> return windows
    }
    return if (fullPathOf(plain) == plain) plain else windows
}

/** Whether this verbatim path names a drive's root or below, `\\?\C:\…`. */
private fun String.isVerbatimDriveRoot(): Boolean {
    val drive = removePrefix(VERBATIM_PREFIX)
    return drive.length >= 3 && drive[1] == ':' && drive[2] == '\\'
}

/**
 * Rust's `LEGACY_MAX_PATH`: the longest path, its NUL counted, that may lose its verbatim prefix. A link target this
 * long or longer is stored behind `\\?\` by [storedLinkTarget].
 */
internal const val LEGACY_MAX_PATH = 260

internal const val VERBATIM_PREFIX = "\\\\?\\"

internal const val VERBATIM_UNC_PREFIX = "\\\\?\\UNC\\"
