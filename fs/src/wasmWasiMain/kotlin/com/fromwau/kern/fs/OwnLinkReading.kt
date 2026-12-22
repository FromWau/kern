package com.fromwau.kern.fs

import com.fromwau.kern.host.Errno
import com.fromwau.kern.path.Path

// One thread runs a WASI module, so a plain flag is enough.
private var readingLinks = false

/**
 * What [read] answers while kern reads links itself, or null when it already does: a failure on the way of kern's own
 * link reading is answered as the runtime gave it, never read again for links.
 */
private fun <T : Any> ownLinkReading(read: () -> T?): T? {
    if (readingLinks) return null
    readingLinks = true
    try {
        return read()
    } finally {
        readingLinks = false
    }
}

/**
 * Whether looking [path] up follows more links than Linux does, by kern's own link reading. wasmtime on a Windows host
 * answers a loop as `EIO`, Windows' ERROR_TOO_MANY_LINKS having no errno of its own, and a name below a looping file
 * link as `ENOTDIR`, where a Linux host answers `ELOOP` itself.
 */
internal fun linksGoRoundAfter(
    path: Path,
    errno: Int,
): Boolean {
    if (errno != Errno.EIO.wasi && errno != Errno.ENOTDIR.wasi) return false
    return ownLinkReading { path.linksGoRound() } ?: false
}

/**
 * [call] on [path], which looks it up following the links on the way, and the one at its last name when [follow]. On a
 * Windows host a link made while its target was missing is a file link, and once that target is a folder wasmtime
 * refuses to follow it: `EISDIR` at the last name, `ENOTDIR` in the middle. On either, with links on the way, kern
 * reads them itself and calls again on where they lead, as Linux and Windows native follow them; a failure names the
 * path the first call's failure named.
 */
internal inline fun <T> withLinksFollowed(
    path: Path,
    follow: Boolean,
    call: (at: Path, follow: Boolean) -> T,
): T = try {
    call(path, follow)
} catch (e: OsCallFailure) {
    if (e.errno != Errno.EISDIR.wasi && e.errno != Errno.ENOTDIR.wasi) throw e
    val followed = linksFollowed(path, follow, named = e.path) ?: throw e
    try {
        call(followed.path, followed.followLast)
    } catch (retried: OsCallFailure) {
        throw retried.naming(e.path)
    }
}

/** Where kern's own link reading says a lookup lands: [path], whose last name is still followed when [followLast]. */
internal data class LinksFollowed(val path: Path, val followLast: Boolean)

/**
 * Where the links on the way to [path] lead, and its last name's when [follow], by kern's own link reading, ending in a
 * separator when [path] does; null when no link is on the way, or while kern already reads links. Throws why the links
 * cannot be followed, naming [named].
 */
internal fun linksFollowed(
    path: Path,
    follow: Boolean,
    named: Path,
): LinksFollowed? = ownLinkReading {
    var linked = false
    val entries = { at: Path -> entryAt(at).also { if (it is Entry.Link) linked = true } }
    try {
        followedBy(path, follow, entries)
            .takeIf { linked }
            ?.let { if (path.hasTrailingSeparator) it.copy(path = it.path / "") else it }
    } catch (e: OsCallFailure) {
        if (linked) throw e.naming(named) else null
    }
}

private fun followedBy(
    path: Path,
    follow: Boolean,
    entryAt: (Path) -> Entry,
): LinksFollowed {
    val name = path.nameOrNull()
    val folder = path.parentOrNull()
    if (name == null || folder == null) return LinksFollowed(resolveReal(path, entryAt), followLast = false)
    val joined = resolveReal(folder, entryAt) / name
    if (!follow) return LinksFollowed(joined, followLast = false)
    return try {
        LinksFollowed(resolveReal(joined, entryAt), followLast = false)
    } catch (e: OsCallFailure) {
        // Nothing at the end yet, as for a file about to be made: the runtime follows the last name itself.
        if (e.errno != Errno.ENOENT.wasi) throw e
        LinksFollowed(joined, followLast = true)
    }
}

/** This failure led by [path] instead, so a retry on where the links lead still names the path the caller asked for. */
internal fun OsCallFailure.naming(path: Path): OsCallFailure =
    if (path == this.path) this else OsCallFailure(ioCause, path, words, errno, cause = this)
