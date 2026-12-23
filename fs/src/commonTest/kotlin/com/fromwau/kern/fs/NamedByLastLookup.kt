package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.entry
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.result.map

/**
 * The file system's lookups with a name below [top] taken in any case, as Linux answers them for a FUSE file system
 * that ignores case: a folder held open is named by the spelling anything on its way was last looked up by, and a real
 * path repeats the one it is asked by. Only where [holds] is a folder held open. Those at [unlistable] may not be
 * listed, and those at [heeding] heed case. Each of [aliases] is another name for the one it leads to, which its folder
 * does not list, and neither does one list what is [hidden]. With [numberedAs] a file has one key for all names that
 * gives the same and another for any other, as where a client makes up its
 * own numbers. The tree must not change, since it is looked at once.
 */
internal class NamedByLastLookup(
    top: Path,
    private val holds: Boolean,
    private val unlistable: Set<Path> = emptySet(),
    private val aliases: Map<String, String> = emptyMap(),
    private val hidden: Set<String> = emptySet(),
    private val hasKeys: Boolean = true,
    private val numberedAs: ((String) -> String)? = null,
    heeding: Set<Path> = emptySet(),
) : WalkLookups by SystemLookups {
    private val realTop = top.realPath().assertSuccess()
    private val lastNames = mutableMapOf<Path, OsString>()

    /** The names each folder lists, those that differ only in case together. */
    private val listings = mutableMapOf<Path, Map<String, List<OsString>>>()
    private val heeding = heeding.mapTo(mutableSetOf()) { it.realPath().assertSuccess() }
    private val meantBy = aliases.mapKeys { it.key.lowercase() }
    private val refused by lazy { unlistable.mapTo(mutableSetOf()) { found(it, followLast = true).at } }
    private val linkTargets = mutableMapOf<Path, Path?>()

    override val tellsListedNames: Boolean get() = false

    override val secondRoot: Path? get() = null

    /** What a path leads to: [at], as it is on disk, and [asked], with each name as it was asked for. */
    private class Found(val at: Path, val asked: Path)

    private data class Asked(val path: Path, val followLast: Boolean, val from: Path?)

    /** What each path led to, with the names looked up on the way there. */
    private val answers = mutableMapOf<Asked, Pair<Found, List<Pair<Path, OsString>>>>()

    private fun listed(
        folder: Path,
        name: OsString,
    ): OsString {
        val names = listings.getOrPut(folder) {
            (SystemLookups.list(folder) as? Result.Success)?.value.orEmpty()
                .map { it.nameOrEmpty() }.groupBy { "$it".lowercase() }
        }
        if (folder in heeding) {
            val meant = aliases["$name"]?.let { OsString(it) } ?: name
            val inAnyCase = names["$meant".lowercase()] ?: return meant
            // A disk that ignores case would find the one in another case.
            return if (meant in inAnyCase) meant else OsString("$meant is not there")
        }
        val text = "$name".lowercase()
        return names[meantBy[text]?.lowercase() ?: text]?.last() ?: name
    }

    private fun linkTarget(
        at: Path,
        isAsked: Boolean,
    ): Path? = if (!isAsked) null else linkTargets.getOrPut(at) {
        if (SystemLookups.isLink(at) == Ok(true)) SystemLookups.linkTarget(at) else null
    }

    private fun found(
        path: Path,
        followLast: Boolean,
        from: Found? = null,
    ): Found {
        // The same is asked many times, and only the names it is asked by change what is answered next.
        val asked = Asked(path, followLast, from?.asked)
        val answer = answers.getOrPut(asked) {
            val lookedUp = mutableListOf<Pair<Path, OsString>>()
            resolved(asked, from, lookedUp) to lookedUp
        }
        lastNames += answer.second
        return answer.first
    }

    private fun resolved(
        asked: Asked,
        from: Found?,
        lookedUp: MutableList<Pair<Path, OsString>>,
    ): Found {
        val path = asked.path
        var found = if (path.isAbsolute || from == null) Found(path.root(), path.root()) else from
        val names = path.steps()
        for ((val index, val name = value) in names.withIndex()) {
            if (name == OsString(".")) continue
            found = if (name == OsString("..")) {
                Found(found.at.folderOrDot(), found.asked.folderOrDot())
            } else {
                val isBelow = found.at.startsWith(realTop)
                val at = found.at.entry(if (isBelow) listed(found.at, name) else name)
                if (isBelow) lookedUp += at to name
                val target = linkTarget(at, isAsked = asked.followLast || index < names.lastIndex)
                if (target == null) {
                    Found(at, found.asked.entry(name))
                } else {
                    resolved(Asked(target, followLast = true, found.asked), found, lookedUp)
                }
            }
        }
        return found
    }

    /** Where the system says what is at [at] is. */
    private fun named(at: Path): Path {
        if (!at.startsWith(realTop)) return at
        var listed = realTop
        return at.steps().drop(realTop.steps().size).fold(realTop) { place, name ->
            listed = listed.entry(name)
            place.entry(lastNames[listed] ?: name)
        }
    }

    private val numbers = mutableMapOf<Pair<FileKey, String>, Long>()

    /** [key] as what is looked up by [name] has it. */
    private fun numbered(
        key: FileKey,
        name: OsString,
    ): FileKey {
        val same = numberedAs?.invoke("$name") ?: return key
        return FileKey(key.device, numbers.getOrPut(key to same) { numbers.size + 1L })
    }

    private fun refuse(at: Path) {
        if (at in refused) throw OsCallFailure(SystemCause.Denied, at, "listing it is refused")
    }

    private fun shown(names: List<OsString>): List<OsString> = names.filter { "$it" !in hidden }

    override fun isLink(path: Path) = SystemLookups.isLink(found(path, followLast = false).at)

    override fun info(path: Path) = SystemLookups.info(found(path, followLast = true).at)

    override fun ownInfo(path: Path) = SystemLookups.ownInfo(found(path, followLast = false).at)

    override fun ownKey(path: Path): Result<FileKey?, FileError.LookupError> =
        if (!hasKeys) {
            Ok(null)
        } else {
            SystemLookups.ownKey(found(path, followLast = false).at)
                .map { key -> key?.let { numbered(it, path.nameOrEmpty()) } }
        }

    override fun linkTarget(path: Path): Path = SystemLookups.linkTarget(found(path, followLast = false).at)

    override fun realPath(path: Path): Result<Path, FileError.LookupError> {
        val found = found(path, followLast = true)
        return SystemLookups.realPath(found.at).map { found.asked }
    }

    override fun realOrNull(path: Path): Path? = (realPath(path) as? Result.Success)?.value

    override fun resolvedFrom(
        folder: RealFolder,
        link: Path,
    ): Resolved? = null

    override fun list(path: Path): Result<List<Path>, FileError> {
        val at = found(path, followLast = true).at
        try {
            refuse(at)
        } catch (e: OsCallFailure) {
            return Err(inaccessible(path, e))
        }
        return SystemLookups.list(at).map { all -> shown(all.map { it.nameOrEmpty() }).map { path.entry(it) } }
    }

    override fun openFile(
        path: Path,
        followLinks: Boolean,
    ): FileSource = SystemLookups.openFile(found(path, followLinks).at, followLinks)

    override fun openFolder(
        path: Path,
        followLast: Boolean,
        toList: Boolean,
    ): OpenFolder? = if (holds) opened(found(path, followLast), followLast, toList) else null

    private fun opened(
        found: Found,
        followLast: Boolean,
        toList: Boolean,
    ): OpenFolder? {
        if (toList) refuse(found.at)
        return SystemLookups.openFolder(found.at, followLast, toList)?.let { Held(it, found) }
    }

    private inner class Held(
        private val folder: OpenFolder,
        private val found: Found,
    ) : OpenFolder by folder {
        private fun name(name: OsString): OsString =
            found(Path("").entry(name), followLast = false, found).at.nameOrEmpty()

        private fun keyed(
            status: EntryStatus,
            name: OsString,
        ): EntryStatus {
            val key = if (hasKeys) numbered(status.key, name) else FileKey(device = 0, inode = 0)
            return EntryStatus(status.info, key)
        }

        override fun status(): EntryStatus =
            if (numberedAs == null) folder.status() else keyed(folder.status(), found.asked.nameOrEmpty())

        override fun list(): List<OsString> = shown(folder.list())

        override fun statusOf(name: OsString): EntryStatus = keyed(folder.statusOf(name(name)), name)

        override fun infoThrough(name: OsString): FileInfo =
            SystemLookups.info(found(Path("").entry(name), followLast = true, found).at).assertSuccess()

        override fun readLink(name: OsString): OsString = folder.readLink(name(name))

        override fun openFile(
            name: OsString,
            followLast: Boolean,
            about: Path,
        ): FileSource = if (followLast) {
            openFile(found.asked.entry(name), followLinks = true)
        } else {
            folder.openFile(name(name), followLast, about)
        }

        override fun open(
            path: Path,
            followLast: Boolean,
            toList: Boolean,
        ): OpenFolder = checkNotNull(opened(found(path, followLast, found), followLast, toList))

        override fun placeOrNull(): Path = named(found.at)
    }
}
