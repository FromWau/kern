package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.entry
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result

/**
 * Spells each place one way, so one folder or file has one path. A system may repeat the spelling it is asked by, or
 * name a folder by the one it was last looked up in, though a folder on the way ignores case.
 *
 * A name becomes the one already spelled for what is there, such as each on the way to the walk's root, or else the one
 * its folder lists. One that may be of [excluded], or of a folder above one, and cannot be told is an error, never
 * taken for another. With [tellsAll], which is for the paths to leave out, so is any other that cannot be told, and
 * each path found is kept for the next.
 */
internal class ListedSpelling(
    excluded: LeftOut = LeftOut(emptySet(), rootPlace = null),
    private val tellsAll: Boolean = false,
) {
    private val excludedIn = NamesOnTheWay().also { excluded.places.forEach(it::add) }
    private val spelledIn = NamesOnTheWay().also {
        (excluded.places + setOfNotNull(excluded.rootPlace)).forEach(it::add)
    }

    /** Each folder listed so far, by its place, listed again once it changed. */
    private val listings = mutableMapOf<Path, FolderNames>()

    /** Whether each name beside one already spelled is compared with it by key, or only a name that reads so. */
    private val comparesAll = tellsAll || excluded.places.isNotEmpty()

    /** Takes [place] as spelled so already. */
    fun knows(place: Path) = spelledIn.add(place)

    /**
     * The real path [place] so spelled, each folder on the way asked as [folders] does about the names [asks] has,
     * [known] being one that already is. With [failsUntold], a lookup or listing that failed is always the error.
     */
    fun of(
        place: Path,
        folders: FoldersAsked,
        asks: AskedNames = AskedNames.Every,
        known: Path? = null,
        failsUntold: Boolean = false,
    ): Result<Path, FileError.LookupError> {
        if (place == known) return Ok(place)
        val names = place.steps()
        var spelled = place.root()
        for ((val at = index, val name = value) in names.withIndex()) {
            val asIs = spelled.entry(name)
            val before = spelledIn[spelled]
            val isAsked = when (asks) {
                AskedNames.BesideSpelled -> before != null
                AskedNames.ButTheLast -> before != null || at != names.lastIndex
                AskedNames.Every -> true
            }
            val isSpelled = before != null && name in before || known != null && known.startsWith(asIs)
            spelled = if (isSpelled || !isAsked) {
                asIs
            } else {
                val mustTell = tellsAll || excludedIn[spelled]?.mayBe(name) == true
                try {
                    spelled.entry(folders.at(spelled) { it.nameOf(name, spelled, before, mustTell) })
                } catch (e: NameUntold) {
                    val holdsExcluded = tellsAll || excludedIn[spelled] != null
                    if (holdsExcluded || failsUntold && !e.error.isLasting()) return Err(e.error)
                    asIs
                }
            }
        }
        if (tellsAll) spelledIn.add(spelled)
        return Ok(spelled)
    }

    /**
     * The one name of what this folder, at [at], has as [name]: one of those spelled [before] there where it is the
     * same. It is told by the first of these that can:
     *
     * 1. Where a name in ASCII is not there in another case, its folder heeds case and the name is its own, unless it
     *    has the key of one before or may be a short name, which such a folder can take too.
     * 2. The listing has the name, or one that is the same. The key of each name listed is asked only where it matters.
     *    One before that it does not tell, and that may be the same, leaves the name untold.
     * 3. The names before are compared with it by key, and by how they read where there is none.
     *
     * Two names with one key are one, but for hard links. Where a file has no key, or one for each spelling, only its
     * size and its times are left to tell, as [mayBeOneOf] compares them.
     *
     * A path to leave out is compared by key last of all, since each would be compared with every one before it.
     */
    private fun FolderAsked.nameOf(
        name: OsString,
        at: Path,
        before: SpelledNames?,
        mustTell: Boolean,
    ): OsString {
        val same by lazy(LazyThreadSafetyMode.NONE) {
            val others = before?.takeIf { comparesAll || it.mayBe(name) }?.alikeFirst(name)
            others?.let { keyOrNull(name) }?.let { key -> others.firstOrNull { keyOrNull(it) == key } }
        }
        val isItselfInOneCase = when {
            before == null && !tellsAll || !comparesAll -> true
            tellsAll -> !name.hasTilde() && before?.holdsShortName != true
            else -> same == null && !name.hasTilde()
        }
        val other = name.inOtherCase()
        if (isItselfInOneCase && other == name && name.isPlain()) return name
        val heedsCase = name.isAscii() && isMissing(other)
        if (heedsCase && (isItselfInOneCase || tellsAll && isMissing(name))) return name

        val listing = listingOf(this, at)
        val matters = mustTell || comparesAll && same != null
        val listed = listing?.listedAs(name, this, heedsCase, byEach = matters)
        if (listing != null && listed != null) {
            fun mayBeListed(other: OsString): Boolean =
                mustTell && other !in listing && other.mayBeBeyondCase(listed) && mayBeOneOf(other, listOf(listed))

            val listedBefore = before?.alikeFirst(name)?.firstOrNull {
                val byEach = comparesAll && it == same || mayBeListed(it)
                listing.listedAs(it, this, heedsCase, byEach) == listed && statusOrNull(it) != null
            }
            // The root is spelled before anything is known to be left out, so its name may be one that nothing told.
            val isUntoldBefore = listedBefore == null && before?.alikeFirst(name).orEmpty().any {
                mayBeListed(it) && listing.allWithKeyOf(it, this).isEmpty()
            }
            if (isUntoldBefore) throw untold(at.entry(name))
            return listedBefore ?: listed
        }

        val among = nameAmong(name, same, before, listing)
        if (!matters) return among ?: name
        if (among == null || tellsAll && among == name && isListedOtherwise(name, listing)) {
            throw untold(at.entry(name))
        }
        return among
    }

    private fun untold(path: Path) = NameUntold(FileError.Inaccessible(path, SystemCause.Other, null))

    /** Whether [name] is not there. Where it cannot be looked up, the listing may still tell. */
    private fun FolderAsked.isMissing(name: OsString): Boolean = try {
        statusOrNull(name) == null
    } catch (_: NameUntold) {
        false
    }

    /**
     * [same], the one of those spelled [before] in this folder that has the key of [name], which no [listing] tells, or
     * [name] where it is sure to be none of them. Null where neither is: it has no key here, or is one of several hard
     * links.
     */
    private fun FolderAsked.nameAmong(
        name: OsString,
        same: OsString?,
        before: SpelledNames?,
        listing: FolderNames?,
    ): OsString? {
        if (same != null) {
            val info = statusOrNull(name)?.info ?: return null
            if (info.type == FileType.Directory || info.links == 1) return same
            // A plain name in a folder that cannot be listed is taken for a hard link of its own.
            return name.takeIf { listing == null && before?.mayBe(name) != true }
        }
        if (before?.mayBe(name) != true || tellsAll && statusOrNull(name) == null) return name
        if (keyOrNull(name) == null) return null
        // A client that folds case by itself can number a file anew by a spelling only its server knows, so one key for
        // both cases is no proof there. For a path to leave out it is taken for one, or the whole walk would fail.
        val isAnother = if (listing == null) {
            before.areShownNotToBe(name, this, oneKeyTells = tellsAll || tellsListedNames)
        } else {
            listing.spellingsWithKeyOf(name, this).isNotEmpty() ||
                !listing.mayHold(name, this) && !mayBeOneOf(name, before.alikeFirst(name))
        }
        return name.takeIf { isAnother }
    }

    /**
     * Whether what is here as [name], which [listing] does not tell, is sure or likely to be listed by another name. A
     * plain name is not, but by one with its key: its folder only does not show it, as one of snapshots. Nor is one
     * with a `~` that looks like none listed.
     */
    private fun FolderAsked.isListedOtherwise(
        name: OsString,
        listing: FolderNames?,
    ): Boolean = when {
        // The status and not the key, which is null for a name that may not be looked up, and that is an error here.
        listing == null || statusOrNull(name) == null -> false
        name.isPlain() -> listing.allWithKeyOf(name, this).isNotEmpty()
        else -> listing.mayHold(name, this)
    }

    /** The names in [folder], at [at], or null where it may not be listed. */
    private fun listingOf(
        folder: FolderAsked,
        at: Path,
    ): FolderNames? = try {
        // Asked before it is listed, so a change made meanwhile shows the next time.
        val now = folder.info()
        listings[at]?.takeIf { it.isOf(now) } ?: FolderNames(now, folder.list()).also { listings[at] = it }
    } catch (e: NameUntold) {
        if (e.error.isLasting()) null else throw e
    }
}

/**
 * What a walk leaves out: the [places], each spelled as [ListedSpelling] has it, by the names that lead to [rootPlace],
 * where the root was when they were resolved, or null where nobody asked.
 */
internal class LeftOut(
    val places: Set<Path>,
    val rootPlace: Path?,
)

/** Which names of a path [ListedSpelling] asks about. */
internal enum class AskedNames {
    /** Those in a folder where one is spelled already. */
    BesideSpelled,

    /** All but the last, for a file, which is asked about only beside one spelled already. */
    ButTheLast,

    Every,
}

/** The names that lead to some paths, by the folder each is in. */
private class NamesOnTheWay {
    private val byFolder = mutableMapOf<Path, SpelledNames>()

    operator fun get(folder: Path): SpelledNames? = byFolder[folder]

    fun add(path: Path) {
        var folder = path.root()
        for (name in path.steps()) {
            byFolder.getOrPut(folder, ::SpelledNames).add(name)
            folder = folder.entry(name)
        }
    }
}
