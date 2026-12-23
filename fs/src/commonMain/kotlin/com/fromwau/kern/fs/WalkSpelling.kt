package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.entry
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.getOrElse
import com.fromwau.kern.result.getOrNull

/**
 * Spells the real paths [lookups] tells one way, so one place has one path, where the system repeats the spelling it
 * is asked by though a folder on the way ignores case: a name is spelled as its folder lists it, but one that [root],
 * the real path of the walk's root, leads through as it has it there, which is how the walk spells what is below. A
 * name that may be one of [excluded], or a folder above one, and cannot be told is an error, never taken for another.
 * With [tellsAll], for a path to leave out, so is any name whose lookup or listing failed in a way that may pass.
 */
internal class ListedSpelling(
    private val lookups: WalkLookups,
    excluded: Set<Path> = emptySet(),
    private val tellsAll: Boolean = false,
    root: () -> Path,
) {
    private val root: Path by lazy(LazyThreadSafetyMode.NONE, root)
    private val listings = KeptListings()

    /** The names told in folders that cannot be listed, by the folder. */
    private val toldUnlisted = mutableMapOf<Path, MutableSet<OsString>>()

    private val excludedIn = excluded.namesOnTheWay()

    /**
     * The real path [place] so spelled, [known] being one that already is. The last name of a file, [isFile], is told
     * only where it may be an excluded one. With [failsUntold], a lookup or listing that failed is always the error.
     */
    fun of(
        place: Path,
        known: Path? = null,
        isFile: Boolean = false,
        failsUntold: Boolean = tellsAll,
    ): Result<Path, FileError.LookupError> {
        if (lookups.tellsListedNames || known != null && place == known) return Ok(place)
        return try {
            Ok(spelled(place, known, isFile, failsUntold))
        } catch (e: NameUntold) {
            Err(e.error)
        }
    }

    private fun spelled(
        place: Path,
        known: Path?,
        isFile: Boolean,
        failsUntold: Boolean,
    ): Path {
        val names = place.steps()
        var spelled = place.root()
        for ((val at = index, val name = value) in names.withIndex()) {
            val there = spelled.entry(name)
            val isKnown = root.startsWith(there) || known != null && known.startsWith(there)
            val mayBeExcluded = excludedIn[spelled]?.mayBe(name) == true
            if (!isKnown && (mayBeExcluded || !isFile || at < names.lastIndex)) {
                val listed = try {
                    nameIn(spelled, name)
                } catch (e: NameUntold) {
                    if (failsUntold) throw e
                    null
                }
                val untold = FileError.Inaccessible(there, SystemCause.Other, null)
                // The last name is looked for with every spelling it may have, which a folder on the way to it is not.
                val isWay = tellsAll && at < names.lastIndex
                if (listed == null && isWay && !name.isAscii() && !lookups.isMissing(there)) {
                    throw NameUntold(untold)
                }
                val told = listed ?: name.takeUnless { mayBeExcluded } ?: excludedName(spelled, name)
                spelled = spelled.entry(told ?: throw NameUntold(untold))
            } else {
                spelled = there
            }
        }
        return spelled
    }

    /**
     * The name of the excluded one in [folder] that is there as [name], which no listing told, or [name] where it is
     * sure to be none of them. Null where neither is: it has no key here, one that no listed name has, or another hard
     * link that may be the one meant.
     */
    private fun excludedName(
        folder: Path,
        name: OsString,
    ): OsString? {
        val excluded = excludedIn[folder] ?: return name
        return nameAmong(excluded, folder, name, oneKeyTells = false)
    }

    /** [excludedName] for these [excluded], with [oneKeyTells] as [ExcludedNames.areShownNotToBe] takes it. */
    private fun nameAmong(
        excluded: ExcludedNames,
        folder: Path,
        name: OsString,
        oneKeyTells: Boolean,
    ): OsString? {
        val keyOf = { other: OsString -> lookups.keyOrNull(folder.entry(other)) }
        val key = keyOf(name) ?: return null
        val same = excluded.sameFile(name) { keyOf(it) == key }
        if (same != null) {
            val info = lookups.ownInfo(folder.entry(name)).getOrElse { return null }
            return same.takeIf { info.type == FileType.Directory || info.links == 1 }
        }
        val isAnother = try {
            listingOf(folder).getOrNull()?.holdsFileOf(name, keyOf)
                ?: excluded.areShownNotToBe(name, lookups.keyOrNull(folder), oneKeyTells) {
                    lookups.ownStatusOrNull(folder.entry(it))
                }
        } catch (_: NameUntold) {
            false
        }
        return name.takeIf { isAnother }
    }

    /** The name [folder] lists [name] by, or null where nothing tells it, and [NameUntold] where a lookup failed. */
    private fun nameIn(
        folder: Path,
        name: OsString,
    ): OsString? {
        // Where a name in ASCII is not there in another case, its folder heeds case. Beyond ASCII that tells nothing.
        if (name.isAscii()) {
            val other = name.inOtherCase()
            if (other == name || lookups.isMissing(folder.entry(other))) return name
        }
        val onWayToRoot = if (root.startsWith(folder)) root.steps().getOrNull(folder.steps().size) else null
        val listing = listingOf(folder).getOrElse { failure ->
            if (!failure.isLasting()) throw NameUntold(failure)
            // One that may be the root's here or not is left to be told from the excluded ones, which fails too.
            if (!tellsAll) return onWayToRoot?.takeIf { nameUnlisted(folder, name, it) == it }
            val told = if (onWayToRoot == null) name else nameUnlisted(folder, name, onWayToRoot)
            return if (told == onWayToRoot) told else nameToldBefore(folder, told ?: throw NameUntold(failure))
        }
        val keyOf = { other: OsString -> lookups.keyOrNull(folder.entry(other)) }
        val spelled = listing.toldName(name, keyOf)
        return onWayToRoot?.takeIf { spelled != null && listing.toldName(it, keyOf) == spelled } ?: spelled
    }

    /**
     * The name of what [folder], which cannot be listed, has as [name]: [onWayToRoot], by which the root leads through
     * it, where it is that one, and else [name]. Null where it may be either.
     */
    private fun nameUnlisted(
        folder: Path,
        name: OsString,
        onWayToRoot: OsString,
    ): OsString? {
        val way = ExcludedNames(setOf(onWayToRoot))
        if (!way.mayBe(name) || lookups.isMissing(folder.entry(name))) return name
        return nameAmong(way, folder, name, oneKeyTells = true)
    }

    /**
     * The name told before for what [folder], which cannot be listed, has as [name], or else [name]: what is below it
     * would be left out by one of two spellings only, where a link can be told by either.
     */
    private fun nameToldBefore(
        folder: Path,
        name: OsString,
    ): OsString {
        val before = toldUnlisted.getOrPut(folder) { mutableSetOf() }
        val key = lookups.keyOrNull(folder.entry(name))
        val same = before.firstOrNull { key != null && lookups.keyOrNull(folder.entry(it)) == key }
        if (same != null) {
            val info = lookups.ownInfo(folder.entry(name)).getOrElse { throw NameUntold(it) }
            if (info.type == FileType.Directory) return same
        }
        before += name
        return name
    }

    private fun listingOf(folder: Path): Result<FolderNames, FileError.LookupError> {
        // Asked before it is listed, so a change made meanwhile shows the next time.
        val now = lookups.ownInfo(folder).getOrElse { return Err(it) }
        val names = listings.of(folder, now) {
            val entries = lookups.list(folder).getOrElse { return Err(it.about(folder)) }
            FolderNames(now, entries.mapTo(mutableSetOf()) { it.nameOrEmpty() })
        }
        return Ok(names)
    }
}

/** The names that lead to these excluded paths, by the folder each is in. */
internal fun Set<Path>.namesOnTheWay(): Map<Path, ExcludedNames> =
    flatMap { path -> generateSequence(path) { it.folderOrNull() }.filter { it.folderOrNull() != null } }
        .groupBy({ it.folderOrDot() }, { it.nameOrEmpty() })
        .mapValues { ExcludedNames(it.value.toSet()) }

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

internal fun WalkLookups.isMissing(path: Path): Boolean = ownInfo(path).let {
    it is Result.Error && it.error is FileError.NotFound
}

/** What is at [path] itself, null where nothing is, and [NameUntold] where that cannot be looked up. */
private fun WalkLookups.ownStatusOrNull(path: Path): EntryStatus? = when (val own = ownInfo(path)) {
    is Result.Success -> EntryStatus(own.value, keyOrNull(path) ?: FileKey(device = 0, inode = 0))
    is Result.Error if own.error is FileError.NotFound -> null
    is Result.Error -> throw NameUntold(own.error)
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

    /** What [toldName] answered, so many links by one spelling look at the other names once. */
    private val told = mutableMapOf<OsString, OsString?>()

    /** Whether the folder, by now [now], still holds what it did, as far as its times tell. */
    fun isOf(now: FileInfo): Boolean = now.modifiedAt == folder.modifiedAt && now.changedAt == folder.changedAt

    operator fun contains(name: OsString): Boolean = name in names

    /**
     * The one name listed for what is there as [name], or null where none is sure to be. A name beyond ASCII that is
     * not listed is told by its file key, [keyOf], since file systems differ in what they take for one name.
     */
    fun toldName(
        name: OsString,
        keyOf: (OsString) -> FileKey?,
    ): OsString? = told.getOrPut(name) { asciiName(name) ?: namesOfKey(name, keyOf).singleOrNull() }

    /** Whether what is there as [name] is sure to be listed, by that name or by one with its file key. */
    fun holdsFileOf(
        name: OsString,
        keyOf: (OsString) -> FileKey?,
    ): Boolean = name in names || namesOfKey(name, keyOf).isNotEmpty()

    /** Every name that may be listed for what is there as [name]: the told one, or else each that differs in case. */
    fun mayBeNames(
        name: OsString,
        keyOf: (OsString) -> FileKey?,
    ): Collection<OsString> {
        asciiName(name)?.let { return listOf(it) }
        return namesOfKey(name, keyOf).ifEmpty { byFold[name.folded()].orEmpty() }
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

/** The [names] of the excluded files in one folder, and which others there may be spellings of them. */
internal class ExcludedNames(private val names: Set<OsString>) {
    private val byFold = names.groupBy { it.folded() }
    private val beyondAscii = names.filterNot { it.isAscii() }

    /** Those of these that differ from [name] only in case. */
    private fun inCase(name: OsString): List<OsString> = byFold[name.folded()].orEmpty()

    /** Those of these that [name] may be a spelling of that differs in more than case. */
    private fun beyondCase(name: OsString): Collection<OsString> = if (name.isAscii()) beyondAscii else names

    fun mayBe(name: OsString): Boolean = inCase(name).isNotEmpty() || beyondCase(name).isNotEmpty()

    /** The first of these [name] may be a spelling of that [isSame] says is its file, or null for none. */
    fun sameFile(
        name: OsString,
        isSame: (OsString) -> Boolean,
    ): OsString? = (inCase(name) + beyondCase(name)).firstOrNull(isSame)

    /**
     * What these names showed of their folder, and its key then, so another one there by now is asked again. Not
     * each is told apart so: two file systems mounted there in turn can give their top folders one key.
     */
    private var shown: Pair<FileKey, SpellingsAre>? = null

    /**
     * Whether what is there as [name], whose key is none of theirs, is sure to be none of these in a folder that cannot
     * be listed and has the key [folder]. [statusOf] looks a name up in it, null for one that is not there. With
     * [oneKeyTells], one key for both cases of a name shows that every spelling of a file has it.
     */
    fun areShownNotToBe(
        name: OsString,
        folder: FileKey?,
        oneKeyTells: Boolean,
        statusOf: (OsString) -> EntryStatus?,
    ): Boolean {
        val spellings = name.spellingsShown(statusOf) ?: shownByThese(folder, statusOf)
        if (spellings == SpellingsAre.Untold || spellings == SpellingsAre.OneFile && !oneKeyTells) return false
        // A client can fold ASCII case itself and still number a spelling anew that only its server takes for the same,
        // as SMB may. One that heeds case can take both forms of an accent for one name and number each, as sshfs over
        // APFS may. Either is one file with one size and one set of times, but while it is written.
        val alike = beyondCase(name).filter { spellings == SpellingsAre.OneFile || it.mayDifferInAccent(name) }
        if (alike.isEmpty()) return true
        val there = statusOf(name) ?: return false
        return alike.none { statusOf(it)?.info?.looksLike(there.info) == true }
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

    /** Whether [name] is one of these. */
    operator fun contains(name: OsString): Boolean = name in names

    /**
     * The name [folder] lists [name] by, or that of the one of these it is. [listing] gives the names listed there and
     * throws where it cannot be listed. It fails too where [name] may be one of these and nothing tells, which
     * [oneKeyTells] is for as in [areShownNotToBe].
     */
    fun listedName(
        name: OsString,
        folder: OpenFolder,
        oneKeyTells: Boolean,
        listing: () -> FolderNames,
    ): OsString {
        val key = folder.keyOrNull(name)
        val same = if (key == null) null else sameFile(name) { folder.keyOrNull(it) == key }
        // A folder has one name, so what is excluded below it is left out by the name the excluded one has for it.
        if (same != null && folder.statusOf(name).info.type == FileType.Directory) return same
        val listed = try {
            listing()
        } catch (e: Exception) {
            val isAnother = key != null && same == null && inCase(name).isEmpty() &&
                areShownNotToBe(name, folder.status().key, oneKeyTells) { folder.statusOrNull(it) }
            return if (isAnother) name else throw e
        }
        if (name in listed) {
            // One file with one hard link has one name, so the folder was changed since it was listed.
            val isRenamed = same != null && same in inCase(name) && folder.statusOf(name).info.links == 1
            return if (isRenamed) same else name
        }
        listed.toldName(name, folder::keyOrNull)?.let { return it }
        if (same != null) return same
        if (listed.holdsFileOf(name, folder::keyOrNull)) return name
        throw OsCallFailure(SystemCause.Other, Path("").entry(name), "it may be an excluded one by another spelling")
    }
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
