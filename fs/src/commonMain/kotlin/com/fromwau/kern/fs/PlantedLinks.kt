package com.fromwau.kern.fs

import com.fromwau.kern.host.Errno
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.host.effectiveUserId
import com.fromwau.kern.host.valueHere
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.entry
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.getOrElse
import com.fromwau.kern.result.map
import com.fromwau.kern.text.InternalKernApi

// Linux's fs.protected_symlinks refuses to follow a link another user left in a folder such as /tmp, but only to a call
// that follows one. Kern reads a link itself to put a temp file beside its target, so it keeps the same rule itself.

/** What one lookup says of an entry besides its content: its [type], what tells it from any other, its owner's id. */
internal class EntryOwner(
    val type: FileType,
    val key: FileKey,
    val user: Long,
    /** The permission bits, the sticky bit among them. */
    val mode: Int,
)

/** A symlink holding [target], as written, whose [owner] is known, and the [folder] it lies in, read in one look. */
internal class OwnedLink(
    val target: OsString,
    val owner: Long,
    val folder: EntryOwner,
) {
    /**
     * Whether Linux's `fs.protected_symlinks` lets the user [me] follow this link: always outside a folder that is
     * sticky and writable by everyone, and in one only a link of [me] or of the folder's owner. Root is no exception.
     */
    fun mayBeFollowedBy(me: Long?): Boolean =
        folder.mode and STICKY_AND_SHARED != STICKY_AND_SHARED || owner == me || owner == folder.user
}

/** The sticky bit and the write bit for others, `1002`, as `/tmp` has them. */
private const val STICKY_AND_SHARED = 0b001_000_000_010

/** How kern learns who owns a link, which a test replaces to stand for another user. */
internal interface LinkOwners {
    /** The user this process acts as, or null when it cannot be told, so no link counts as this user's own. */
    val me: Long?

    /**
     * The symlink at [path] itself, or null when no link is there. Its owner and its target are those of one link, also
     * while another program replaces it. Throws why it could not be read.
     */
    fun linkAt(path: Path): OwnedLink?

    /** What tells the entry at [path] itself from any other, throwing why it could not be looked up. */
    fun ownKeyAt(path: Path): FileKey
}

/** The system's own [LinkOwners]; null on Windows, which has no sticky folders, and WASI, which names no owner. */
internal expect val systemLinkOwners: LinkOwners?

/**
 * [LinkOwners] from two lookups by path, for the platforms that cannot read a link they hold open. [own] looks up an
 * entry itself and [followed] what a path leads to, each throwing why it could not.
 */
internal class LinkOwnersByPath(
    private val own: (Path) -> EntryOwner,
    private val followed: (Path) -> EntryOwner,
    private val readTarget: (Path) -> OsString = ::readLinkTarget,
) : LinkOwners {
    override val me: Long? get() = effectiveUserId

    override fun ownKeyAt(path: Path): FileKey = own(path).key

    // Nobody else can make a link of this user's or the folder owner's, nor move one out of a sticky folder, so a
    // target read between two looks at one such link is that link's.
    override fun linkAt(path: Path): OwnedLink? {
        repeat(LINK_LOOKS) {
            val before = notFoundAsNull { own(path) } ?: return null
            if (before.type != FileType.Symlink) return null
            val folder = followed(path.folderOrDot())
            val target = try {
                readTarget(path)
            } catch (_: Exception) {
                // Gone or replaced since, which the next look tells.
                return@repeat
            }
            val after = notFoundAsNull { own(path) } ?: return null
            if (after.key == before.key && after.user == before.user) return OwnedLink(target, before.user, folder)
        }
        throw OsCallFailure(SystemCause.Other, path, "the link was replaced each time it was read")
    }
}

private const val LINK_LOOKS = 4

/** Where a write or an open of a path lands: at [path], a link at its last name followed only when [followLinks]. */
internal data class WriteTarget(
    val path: Path,
    val followLinks: Boolean,
)

/**
 * The file a write acts on: what a symlink points at, so the temp file, the backup and a restore land beside it
 * and the link survives. A chain of links whose last target is missing leads to that missing path. A loop, like any
 * path that cannot be resolved, is used as given.
 *
 * @return the target; [FileError.Inaccessible] naming this path with [SystemCause.Denied], as Linux answers itself,
 *   when a link in the chain is one [OwnedLink.mayBeFollowedBy] refuses.
 */
internal fun Path.writeTarget(
    owners: LinkOwners? = systemLinkOwners,
): Result<WriteTarget, FileError.LookupError> {
    if (owners == null) return Ok(WriteTarget(targetBySystem(), followLinks = true))
    val end = checkedChainEnd(owners).getOrElse { return Err(it) } ?: return Ok(WriteTarget(this, followLinks = false))
    // A link of /proc to an open file reads as a name that file may no longer have, or that names another file.
    val bySystemAlone = end.isLedToByProc() && followedExists(this) && fileKeyOrNull(this) != fileKeyOrNull(end.path)
    if (bySystemAlone) return Ok(WriteTarget(this, followLinks = true))
    val target = try {
        when {
            followedExists(end.path) -> end.path.realEntryOr(realPath(end.path), owners)
            else -> end.path
        }
    } catch (_: Exception) {
        end.path
    }
    return Ok(WriteTarget(target, followLinks = false))
}

/**
 * What an open of this path to append to or to lock opens: the end of its links, which it then follows no further, or
 * all of them again where the system alone can, as for a loop it answers with its own error.
 *
 * @return the target, or what [writeTarget] answers for a link it refuses.
 */
internal fun Path.openTarget(owners: LinkOwners?): Result<WriteTarget, FileError.LookupError> {
    val bySystem = WriteTarget(this, followLinks = true)
    if (owners == null) return Ok(bySystem)
    val end = checkedChainEnd(owners).getOrElse { return Err(it) }
    return Ok(if (end == null || end.isLedToByProc()) bySystem else WriteTarget(end.path, followLinks = false))
}

/**
 * Whether this path leads elsewhere by now than to [target], where [openTarget] said it does: a link on the way was
 * switched since. A path whose target is itself, or one the system follows in the open, is not looked at again.
 *
 * @return what [openTarget] answers for a link it refuses.
 */
internal fun Path.isSwitchedFrom(
    target: WriteTarget,
    owners: LinkOwners?,
): Result<Boolean, FileError.LookupError> {
    if (target.followLinks || target.path == this) return Ok(false)
    return openTarget(owners).map { it != target }
}

/**
 * [isSwitchedFrom], asked before an open that would make a missing file at [target]: a file a link led to before is
 * not made again. One that is there answers false without another look at the links.
 */
internal fun Path.isMissingAndSwitchedFrom(
    target: WriteTarget,
    owners: LinkOwners?,
): Result<Boolean, FileError.LookupError> {
    if (target.followLinks || target.path == this || followedExists(target.path)) return Ok(false)
    return isSwitchedFrom(target, owners)
}

/** Where a chain of links leads: [path], held by [lastLink], or the start itself where [lastLink] is null. */
internal class ChainEnd(
    val path: Path,
    private val lastLink: Path?,
) {
    /**
     * Whether the last link lies in `/proc`, where only the kernel makes links: one to an open file leads to that file
     * itself, whatever the path it reads as names by now.
     */
    fun isLedToByProc(): Boolean = lastLink != null && realPathOrNull(lastLink.folderOrDot())?.startsWith(PROC) == true
}

private val PROC = Path("/proc")

/** [writeTarget] as the system resolves it, whoever the links belong to. */
@OptIn(InternalKernApi::class)
private fun Path.targetBySystem(): Path = try {
    if (followedExists(this)) realPath(this) else linkChainEnd() ?: this
} catch (_: Exception) {
    this
}

/**
 * [real], what this path resolved to, when that is the entry at this path itself, else the entry's own real path, so a
 * link put there meanwhile never lends the path its target. Throws why that cannot be had.
 */
internal fun Path.realEntryOr(
    real: Path,
    owners: LinkOwners,
): Path {
    val name = nameOrNull() ?: return real
    val sameEntry = try {
        owners.ownKeyAt(this) == owners.ownKeyAt(real)
    } catch (_: Exception) {
        false
    }
    return if (sameEntry) real else realPath(folderOrDot()).entry(name)
}

/**
 * Where the links starting at this path lead, as [linkChainEnd] follows them, each looked at by [owners] first: this
 * path, without a trailing separator, when it is no link; null when they go round; and [FileError.Inaccessible] naming
 * this path for one that [OwnedLink.mayBeFollowedBy] refuses. Without [owners] every link is followed.
 */
internal fun Path.checkedChainEnd(owners: LinkOwners?): Result<ChainEnd?, FileError.LookupError> {
    if (owners == null) return Ok(linkChainEnd()?.let { ChainEnd(it, lastLink = null) })
    // Linux judges `link/` as it judges `link`.
    var end = withoutTrailingSeparator()
    var lastLink: Path? = null
    repeat(LINKS_FOLLOWED + 1) {
        if (unsupportedHere(end) != null || !isSymlink(end)) return Ok(ChainEnd(end, lastLink))
        val link = try {
            owners.linkAt(end)
        } catch (e: Exception) {
            return Err(inaccessible(this, e))
        } ?: return Ok(ChainEnd(end, lastLink))
        if (!link.mayBeFollowedBy(owners.me)) return Err(refusedLink())
        lastLink = end
        end = linkedPath(end, Path(link.target))
    }
    return Ok(null)
}

/** What a lookup of this path answers on Linux for a link `fs.protected_symlinks` refuses to follow. */
private fun Path.refusedLink(): FileError.LookupError =
    inaccessible(this, OsCallFailure(SystemCause.Denied, this, REFUSED_LINK, Errno.EACCES.valueHere()))

private const val REFUSED_LINK = "Permission denied: a link another user left in a shared folder is refused"
