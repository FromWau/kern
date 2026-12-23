package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.entry
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.getOrElse

/**
 * Spells each place one way, so one folder or file has one path, where the system repeats the spelling it is asked by,
 * or names a folder by the one it was last looked up in, though a folder on the way ignores case. A name is one already
 * spelled for what is there, such as each on the way to the walk's root, or else the one its folder lists. A name that
 * may be one of [excluded], or a folder above one, and cannot be told is an error, never taken for another. With
 * [tellsAll], which is for the paths to leave out, so is any other that cannot be told, and each name found is kept for
 * the next.
 */
internal class ListedSpelling(
    excluded: LeftOut = LeftOut(emptySet(), rootPlace = null),
    private val tellsAll: Boolean = false,
) {
    private val excludedIn = NamesOnTheWay().also { excluded.places.forEach(it::add) }
    private val spelledIn = NamesOnTheWay().also {
        (excluded.places + setOfNotNull(excluded.rootPlace)).forEach(it::add)
    }
    private val listings = KeptListings()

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
     * 1. Where a name in ASCII is not there in another case, its folder heeds case, and the name is its own. It is not
     *    where it has the key of one before, or may be a short name, which such a folder can take too.
     * 2. The listing has the name, or one that is the same. The key of each name listed is asked only where it matters.
     *    One before that it does not tell, and that may be the same, leaves the name untold.
     * 3. The names before are compared with it by key, and by how they read where there is none.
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
            tellsAll -> !name.isShortened() && before?.holdsShortened != true
            else -> same == null && !name.isShortened()
        }
        val other = name.inOtherCase()
        if (isItselfInOneCase && other == name && name.differsOnlyInCase()) return name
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
                mayBeListed(it) && listing.namesWithKeyOf(it, ::keyOrNull).isEmpty()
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
            listing.holdsFileOf(name, ::keyOrNull) ||
                !listing.mayHold(name, this) && !mayBeOneOf(name, before.alikeFirst(name).filter { it !in listing })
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
        listing == null || statusOrNull(name) == null -> false
        name.differsOnlyInCase() -> listing.namesWithKeyOf(name, ::keyOrNull).isNotEmpty()
        else -> listing.mayHold(name, this)
    }

    /** The names in [folder], at [at], or null where it may not be listed. */
    private fun listingOf(
        folder: FolderAsked,
        at: Path,
    ): FolderNames? = try {
        // Asked before it is listed, so a change made meanwhile shows the next time.
        val now = folder.info()
        listings.of(at, now) { FolderNames(now, folder.list()) }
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

/** How [ListedSpelling] asks folders about their names, each call throwing [NameUntold] for one that failed. */
internal interface FoldersAsked {
    /** What [ask] answers of the folder at the place [folder]. */
    fun <T> at(
        folder: Path,
        ask: (FolderAsked) -> T,
    ): T
}

/** One folder of [FoldersAsked]. */
internal interface FolderAsked {
    /** As [WalkLookups.tellsListedNames] has it. */
    val tellsListedNames: Boolean

    fun info(): FileInfo

    /** What tells this folder from any other, or null for none. */
    fun key(): FileKey?

    fun list(): Set<OsString>

    /** What is at [name] itself, or null where nothing is. */
    fun statusOrNull(name: OsString): EntryStatus?

    /** The key of what is at [name] itself, or null where it has none or may not be looked up. */
    fun keyOrNull(name: OsString): FileKey?
}

/** Each folder asked by its path. */
internal class FoldersByPath(private val lookups: WalkLookups) : FoldersAsked {
    override fun <T> at(
        folder: Path,
        ask: (FolderAsked) -> T,
    ): T = ask(At(folder))

    private inner class At(private val folder: Path) : FolderAsked {
        override val tellsListedNames: Boolean get() = lookups.tellsListedNames

        override fun info(): FileInfo = lookups.ownInfo(folder).getOrElse { throw NameUntold(it) }

        override fun key(): FileKey? = lookups.keyOrNull(folder)

        override fun list(): Set<OsString> = lookups.list(folder).getOrElse { throw NameUntold(it.about(folder)) }
            .mapTo(mutableSetOf()) { it.nameOrEmpty() }

        override fun statusOrNull(name: OsString): EntryStatus? = when (val own = lookups.ownInfo(folder.entry(name))) {
            is Result.Success -> EntryStatus(own.value, keyOrNull(name) ?: FileKey(device = 0, inode = 0))
            is Result.Error if own.error is FileError.NotFound -> null
            is Result.Error -> throw NameUntold(own.error)
        }

        override fun keyOrNull(name: OsString): FileKey? = lookups.keyOrNull(folder.entry(name))
    }
}

/** Each folder held open while it is asked, at its place as [places] opens it. */
internal class FoldersHeld(
    private val lookups: WalkLookups,
    private val places: Places,
) : FoldersAsked {
    override fun <T> at(
        folder: Path,
        ask: (FolderAsked) -> T,
    ): T = asked(folder) { places.open(folder, toList = false).use { ask(At(folder, it)) } }

    private inline fun <T> asked(
        path: Path,
        ask: () -> T,
    ): T = try {
        ask()
    } catch (e: NameUntold) {
        throw e
    } catch (e: Exception) {
        throw NameUntold(lookups.plainPlace(path).lookupFailure(lookups.plainFailure(e)))
    }

    private inner class At(
        private val at: Path,
        private val folder: OpenFolder,
    ) : FolderAsked {
        override val tellsListedNames: Boolean get() = lookups.tellsListedNames

        override fun info(): FileInfo = asked(at) { folder.status().info }

        override fun key(): FileKey? = asked(at) { folder.status().key.takeIf { it.tellsFiles() } }

        override fun list(): Set<OsString> = asked(at) { places.open(at, toList = true).use { it.list().toSet() } }

        override fun statusOrNull(name: OsString): EntryStatus? = asked(at.entry(name)) { folder.statusOrNull(name) }

        override fun keyOrNull(name: OsString): FileKey? = try {
            statusOrNull(name)?.key?.takeIf { it.tellsFiles() }
        } catch (e: NameUntold) {
            if (e.error.isLasting()) null else throw e
        }
    }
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

/**
 * The key of what is at [path] itself, or null where it has none or may not be looked up: a system that numbers no
 * files gives each a 0. Throws [NameUntold] for a lookup that failed otherwise.
 */
internal fun WalkLookups.keyOrNull(path: Path): FileKey? =
    ownKey(path).getOrElse { if (it.isLasting()) null else throw NameUntold(it) }?.takeIf { it.tellsFiles() }

/** The real path of [path], or null where nothing has one, and [NameUntold] where it has one that was not told. */
internal fun WalkLookups.realOrUntold(path: Path): Path? = realOrUnless(path) { it.leavesPlaceUntold() }

/** The real path of [path], or null where telling it failed, and [NameUntold] where that failure [isUntold]. */
internal inline fun WalkLookups.realOrUnless(
    path: Path,
    isUntold: (FileError.LookupError) -> Boolean,
): Path? = realOrNull(path) ?: when (val real = realPath(path)) {
    is Result.Success -> real.value
    is Result.Error -> if (isUntold(real.error)) throw NameUntold(real.error) else null
}

/** What a place is called was not told, for [error]. */
internal class NameUntold(val error: FileError.LookupError) : Exception("$error")

/** Whether this says that a path is gone or may not be looked at, so asking again would tell no more. */
internal fun FileError.isLasting(): Boolean = when (this) {
    is FileError.NotFound, is FileError.NotADirectory -> true
    is FileError.Inaccessible -> cause == SystemCause.Denied || cause == SystemCause.NotFound
    else -> false
}

/** Whether what failed so may have a real path all the same. Some Windows volumes name none, for other causes. */
internal fun FileError.leavesPlaceUntold(): Boolean = this is FileError.Inaccessible && when (cause) {
    SystemCause.NameTooLong, SystemCause.TooManyOpenFiles, SystemCause.NoResources, SystemCause.InputOutput,
    SystemCause.Interrupted, SystemCause.WouldBlock, SystemCause.Busy,
    -> true
    else -> false
}

/** This error told of [path], which the caller knows, rather than of what was looked up for it. */
internal fun FileError.about(path: Path): FileError.LookupError = when (this) {
    is FileError.NotFound -> FileError.NotFound(path)
    is FileError.Inaccessible -> copy(path = path)
    is FileError.LookupError -> this
    else -> FileError.Inaccessible(path, SystemCause.Other, null)
}

internal fun FileKey.tellsFiles(): Boolean = inode != 0L || inodeHigh != 0L

/** The listings a walk keeps of the folders it has to tell names in, each made once while the folder is unchanged. */
internal class KeptListings {
    private val kept = mutableMapOf<Path, FolderNames>()

    /** The names in [folder], which is [now], listed by [list] unless the kept ones are still of it. */
    inline fun of(
        folder: Path,
        now: FileInfo,
        list: () -> FolderNames,
    ): FolderNames = keptOrNull(folder, now) ?: list().also { keep(folder, it) }

    fun keptOrNull(
        folder: Path,
        now: FileInfo,
    ): FolderNames? = kept[folder]?.takeIf { it.isOf(now) }

    fun keep(
        folder: Path,
        names: FolderNames,
    ) {
        kept[folder] = names
    }
}

/** The [names] a folder was listed to hold when it was [folder]. */
internal class FolderNames(
    private val folder: FileInfo,
    private val names: Set<OsString>,
) {
    private val byFold by lazy(LazyThreadSafetyMode.NONE) { names.groupBy { it.folded() } }
    private val beyondAscii by lazy(LazyThreadSafetyMode.NONE) { names.filterNot { it.isAscii() } }

    /** What [listedName] answered, so many links by one spelling look at the other names once. */
    private val listedNames = mutableMapOf<OsString, OsString?>()

    /** Whether the folder, by now [now], still holds what it did, as far as its times tell. */
    fun isOf(now: FileInfo): Boolean = now.modifiedAt == folder.modifiedAt && now.changedAt == folder.changedAt

    operator fun contains(name: OsString): Boolean = name in names

    /**
     * The one name listed for what is there as [name], or null where none is sure to be. A name beyond ASCII that is
     * not listed is told by its file key, [keyOf], since file systems differ in what they take for one name.
     */
    fun listedName(
        name: OsString,
        keyOf: (OsString) -> FileKey?,
    ): OsString? = listedNames.getOrPut(name) { asciiName(name) ?: namesOfKey(name, keyOf).singleOrNull() }

    /** The one name listed for what is in [folder] as [name], asking for the key of each only with [byEach]. */
    fun listedAs(
        name: OsString,
        folder: FolderAsked,
        heedsCase: Boolean,
        byEach: Boolean,
    ): OsString? = when {
        name in names -> name
        !heedsCase -> listedName(name, folder::keyOrNull) ?: if (byEach) shownName(name, folder) else null
        byEach -> namesWithKeyOf(name, folder::keyOrNull).singleOrNull()
        else -> null
    }

    /** Whether what is there as [name] is sure to be listed, by that name or by one with its file key. */
    fun holdsFileOf(
        name: OsString,
        keyOf: (OsString) -> FileKey?,
    ): Boolean = name in names || namesOfKey(name, keyOf).isNotEmpty()

    /** The names listed that have the key of what is there as [name], which can be a short one the system made. */
    fun namesWithKeyOf(
        name: OsString,
        keyOf: (OsString) -> FileKey?,
    ): List<OsString> {
        val key = keyOf(name) ?: return emptyList()
        return names.filter { keyOf(it) == key }
    }

    /** What [mayHold] answered, so many links by one hidden name look at the listed ones once. */
    private val mayHold = mutableMapOf<OsString, Boolean>()

    /** Whether what is there as [name], which is not listed, may be listed by another name, as [mayBeOneOf] tells. */
    fun mayHold(
        name: OsString,
        folder: FolderAsked,
    ): Boolean = mayHold.getOrPut(name) { folder.mayBeOneOf(name, names) }

    /**
     * The one name listed for what is in [folder] as [name] where [listedName] tells none: the only one with its key,
     * or the only one that differs in case where no key tells, the folder ignores case and both read as one file.
     */
    fun shownName(
        name: OsString,
        folder: FolderAsked,
    ): OsString? {
        namesWithKeyOf(name, folder::keyOrNull).let { same -> if (same.isNotEmpty()) return same.singleOrNull() }
        val inCase = byFold[name.folded()]?.singleOrNull() ?: return null
        val other = name.inOtherCase()
        val ignoresCase = other != name && folder.statusOrNull(other) != null
        if (!ignoresCase || name.spellingsShown(folder::statusOrNull) != null) return null
        val there = folder.statusOrNull(name) ?: return null
        return inCase.takeIf { folder.statusOrNull(it)?.info?.looksLike(there.info) == true }
    }

    /** [name] where it is listed, or the one name that only the case of ASCII letters tells from it. */
    private fun asciiName(name: OsString): OsString? {
        if (name in names) return name
        return byFold[name.folded()]?.singleOrNull()?.takeIf { name.isAscii() && it.isAscii() }
    }

    /** The names listed for the file at [name], those that differ from it only in case where there are any. */
    private fun namesOfKey(
        name: OsString,
        keyOf: (OsString) -> FileKey?,
    ): List<OsString> {
        val key = keyOf(name) ?: return emptyList()
        val inCase = byFold[name.folded()].orEmpty().filter { keyOf(it) == key }
        if (inCase.isNotEmpty()) return inCase
        // Between two names in ASCII only case can differ.
        return (if (name.isAscii()) beyondAscii else names).filter { keyOf(it) == key }
    }
}

/** Names already spelled in one folder, and which others there may be spellings of them. */
private class SpelledNames {
    private val names = mutableSetOf<OsString>()
    private val byFold = mutableMapOf<String, MutableList<OsString>>()
    private val notPlain = mutableListOf<OsString>()

    /** Whether one of these may be a short name. */
    var holdsShortened = false
        private set

    fun add(name: OsString) {
        if (!names.add(name)) return
        byFold.getOrPut(name.folded()) { mutableListOf() } += name
        if (!name.differsOnlyInCase()) notPlain += name
        if (name.isShortened()) holdsShortened = true
    }

    operator fun contains(name: OsString): Boolean = name in names

    /** Those of these that [name] may be a spelling of that differs in more than case. */
    private fun beyondCase(name: OsString): Collection<OsString> = if (name.differsOnlyInCase()) notPlain else names

    /** All of these, those that differ from [name] only in case first. */
    fun alikeFirst(name: OsString): Collection<OsString> = byFold[name.folded()].orEmpty() + names

    /** Whether [name] reads as if it may be a spelling of one of these, for where no key tells. */
    fun mayBe(name: OsString): Boolean = name.folded() in byFold || beyondCase(name).isNotEmpty()

    /**
     * What these names showed of their folder, and its key then, so another one there by now is asked again. Not
     * each is told apart so: two file systems mounted there in turn can give their top folders one key.
     */
    private var shown: Pair<FileKey, SpellingsAre>? = null

    /**
     * Whether what is there as [name], whose key is none of theirs, is sure to be none of these in [folder], which
     * cannot be listed. With [oneKeyTells], one key for both cases of a name shows that every spelling of a file has
     * it.
     */
    fun areShownNotToBe(
        name: OsString,
        folder: FolderAsked,
        oneKeyTells: Boolean,
    ): Boolean {
        val statusOf = folder::statusOrNull
        val spellings = name.spellingsShown(statusOf) ?: shownByThese(folder.key(), statusOf)
        if (spellings == SpellingsAre.Untold || spellings == SpellingsAre.OneFile && !oneKeyTells) return false
        // A client can fold ASCII case itself and still number a spelling anew that only its server takes for the same,
        // as SMB may. One that heeds case can take both forms of an accent for one name and number each, as sshfs over
        // APFS may, or a name and its short one. Each is one file with one size and one set of times, but while it is
        // written. So are two folders made at one time, so only names that can be one are compared.
        val alike = beyondCase(name).filter {
            it.mayReadAs(name) &&
                (spellings == SpellingsAre.OneFile || it.mayDifferInAccent(name) || it.hasTilde() || name.hasTilde())
        }
        if (alike.isEmpty()) return true
        val there = statusOf(name) ?: return false
        return !folder.isOrLooksLikeOneOf(name, there, alike)
    }

    private fun shownByThese(
        folder: FileKey?,
        statusOf: (OsString) -> EntryStatus?,
    ): SpellingsAre {
        shown?.let { (val at = first, val spellings = second) -> if (at == folder) return spellings }
        val spellings = names.firstNotNullOfOrNull { it.spellingsShown(statusOf) } ?: SpellingsAre.Untold
        if (folder != null) shown = folder to spellings
        return spellings
    }
}

/**
 * Whether what is here as [name], if anything, may be what one of [others] is. A file has one size and one set of times
 * by its short name too, though each name may have a key of its own. So a name with a `~` that has a key and looks like
 * none of them is a hidden entry, as `~snapshot`. Any other name is not told so.
 */
private fun FolderAsked.mayBeOneOf(
    name: OsString,
    others: Collection<OsString>,
): Boolean {
    val there = statusOrNull(name) ?: return false
    return !name.hasTilde() || !there.key.tellsFiles() || isOrLooksLikeOneOf(name, there, others)
}

/** Whether what was [there] as [name] has the key of one of [others], or its size and times, or changed meanwhile. */
private fun FolderAsked.isOrLooksLikeOneOf(
    name: OsString,
    there: EntryStatus,
    others: Collection<OsString>,
): Boolean {
    val isOne = others.any { other ->
        val its = statusOrNull(other)
        its != null && (its.key == there.key || its.info.looksLike(there.info))
    }
    // One written between the two lookups looks like none of them.
    return isOne || statusOrNull(name)?.info?.looksLike(there.info) != true
}

internal fun OpenFolder.statusOrNull(name: OsString): EntryStatus? = try {
    statusOf(name)
} catch (e: Exception) {
    if (e.ioCause() == SystemCause.NotFound) null else throw e
}

/** What two spellings of a name that differ in case are in one folder. */
private enum class SpellingsAre {
    /** Names of their own. */
    OtherFiles,

    /** One file, with one key by either, so what has another key is another file. */
    OneFile,

    /** Neither was shown, as where a system numbers one file anew by each spelling. */
    Untold,
}

/** What this name and its other ASCII case show, or null where it is not there, has no letter or tells neither. */
private fun OsString.spellingsShown(statusOf: (OsString) -> EntryStatus?): SpellingsAre? {
    val other = inOtherCase()
    if (other == this) return null
    val key = (statusOf(this) ?: return null).key
    val otherKey = (statusOf(other) ?: return SpellingsAre.OtherFiles).key
    return SpellingsAre.OneFile.takeIf { key == otherKey && key.tellsFiles() }
}

/**
 * Whether some file system may take this for [other]: what either has in ASCII before and after all that is not has to
 * agree but for case. What is between can be read in many ways, as `ß` for `ss`, a dot or a space at the end is dropped
 * by some, and a short name says nothing.
 */
private fun OsString.mayReadAs(other: OsString): Boolean {
    val one = toString().trimEnd('.', ' ')
    val two = other.toString().trimEnd('.', ' ')
    if (hasTilde() || other.hasTilde()) return true
    fun agree(ends: (String) -> String): Boolean {
        val length = minOf(ends(one).length, ends(two).length)
        return ends(one).take(length).equals(ends(two).take(length), ignoreCase = true)
    }
    return agree { text -> text.takeWhile { it.code < 0x80 } } &&
        agree { text -> text.reversed().takeWhile { it.code < 0x80 } }
}

/** Whether this may be a short name, in ASCII or not. */
private fun OsString.hasTilde(): Boolean = '~' in toString()

/** Whether some file system may take this for [other] by more than the case of ASCII letters. */
private fun OsString.mayBeBeyondCase(other: OsString): Boolean =
    !(differsOnlyInCase() && other.differsOnlyInCase()) && mayReadAs(other)

/** Whether this may be [other] with an accent composed otherwise. Neither form of an accent is in ASCII. */
private fun OsString.mayDifferInAccent(other: OsString): Boolean =
    !isAscii() && !other.isAscii() && (hasAccentApart() || other.hasAccentApart())

/** Whether an accent here is a character of its own, as in one of the two forms of a name with one. */
private fun OsString.hasAccentApart(): Boolean = toString().any { it.category == CharCategory.NON_SPACING_MARK }

/** Whether this may be read of the same file as [other], whatever the keys. */
private fun FileInfo.looksLike(other: FileInfo): Boolean =
    type == other.type && size == other.size && modifiedAt == other.modifiedAt && changedAt == other.changedAt

/** This name without its case, so names that differ only in that are equal. */
private fun OsString.folded(): String {
    val text = toString()
    return CharArray(text.length) { text[it].uppercaseChar().lowercaseChar() }.concatToString()
}

/** This name with the case of each ASCII letter the other way. */
private fun OsString.inOtherCase(): OsString {
    val bytes = encodedBytes()
    for (at in bytes.indices) {
        val letter = bytes[at].toInt().toChar()
        if (letter in 'a'..'z' || letter in 'A'..'Z') bytes[at] = (bytes[at].toInt() xor CASE_BIT).toByte()
    }
    return checkNotNull(OsString.fromEncodedBytesOrNull(bytes))
}

/** The bit that tells a small ASCII letter from its capital. */
private const val CASE_BIT = 0x20

internal fun OsString.isAscii(): Boolean = encodedBytes().all { it >= 0 }

/**
 * Whether another plain name can differ from this one only in case: one in ASCII that is no short name of a longer one,
 * as `PROGRA~1` is on a file system that keeps such.
 */
private fun OsString.differsOnlyInCase(): Boolean = encodedBytes().all { it >= 0 && it != SHORTENED }

/** Whether this may be a short name of a longer one. */
private fun OsString.isShortened(): Boolean = isAscii() && !differsOnlyInCase()

/** The tilde before the number of a short name. */
private const val SHORTENED = '~'.code.toByte()
