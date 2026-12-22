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
 * Spells the real paths [lookups] tells one way, so one place has one path, where the system repeats the spelling it
 * is asked by though a folder on the way ignores case: a name is spelled as its folder lists it, but one that [root],
 * the real path of the walk's root, leads through as it has it there, which is how the walk spells what is below. A
 * name that may be one of [excluded], or a folder above one, and cannot be told is an error, never taken for another.
 */
internal class ListedSpelling(
    private val lookups: WalkLookups,
    excluded: Set<Path> = emptySet(),
    root: () -> Path,
) {
    private val root: Path by lazy(LazyThreadSafetyMode.NONE, root)
    private val listings = KeptListings()

    private val excludedIn = excluded.namesOnTheWay()

    /**
     * The real path [place] so spelled, [known] being one that already is. The last name of a file, [isFile], is told
     * only where it may be an excluded one.
     */
    fun of(
        place: Path,
        known: Path? = null,
        isFile: Boolean = false,
    ): Result<Path, FileError.LookupError> {
        if (lookups.tellsListedNames || known != null && place == known) return Ok(place)
        val names = place.steps()
        var spelled = place.root()
        for ((val at = index, val name = value) in names.withIndex()) {
            val there = spelled.entry(name)
            val isKnown = root.startsWith(there) || known != null && known.startsWith(there)
            val mayBeExcluded = excludedIn[spelled]?.mayBe(name) == true
            if (!isKnown && (mayBeExcluded || !isFile || at < names.lastIndex)) {
                val told = nameIn(spelled, name) ?: name.takeUnless { mayBeExcluded } ?: excludedName(spelled, name)
                spelled = spelled.entry(told ?: return Err(FileError.Inaccessible(there, SystemCause.Other, null)))
            } else {
                spelled = there
            }
        }
        return Ok(spelled)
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
        val keyOf = { other: OsString -> lookups.keyOrNull(folder.entry(other)) }
        val key = keyOf(name) ?: return null
        val excluded = excludedIn[folder] ?: return name
        val same = excluded.sameFile(name) { keyOf(it) == key }
        if (same != null) {
            val info = lookups.ownInfo(folder.entry(name)).getOrElse { return null }
            return same.takeIf { info.type == FileType.Directory || info.links == 1 }
        }
        val isAnother = listingOf(folder)?.holdsFileOf(name, keyOf)
            ?: excluded.showCaseHeeded(name) { lookups.ownInfo(folder.entry(it)) is Result.Error }
        return name.takeIf { isAnother }
    }

    /** The name [folder] lists [name] by, or null where that cannot be told. */
    private fun nameIn(
        folder: Path,
        name: OsString,
    ): OsString? {
        // Where a name in ASCII is not there in another case, its folder heeds case. Beyond ASCII that tells nothing.
        if (name.isAscii()) {
            val other = name.inOtherCase()
            if (other == name || lookups.ownInfo(folder.entry(other)) is Result.Error) return name
        }
        val listing = listingOf(folder) ?: return null
        val keyOf = { other: OsString -> lookups.keyOrNull(folder.entry(other)) }
        val spelled = listing.toldName(name, keyOf)
        val onWayToRoot = if (root.startsWith(folder)) root.steps().getOrNull(folder.steps().size) else null
        return onWayToRoot?.takeIf { spelled != null && listing.toldName(it, keyOf) == spelled } ?: spelled
    }

    private fun listingOf(folder: Path): FolderNames? {
        // Asked before it is listed, so a change made meanwhile shows the next time.
        val now = lookups.ownInfo(folder).getOrElse { return null }
        return listings.of(folder, now) {
            val entries = lookups.list(folder).getOrElse { return null }
            FolderNames(now, entries.mapTo(mutableSetOf()) { it.nameOrEmpty() })
        }
    }
}

/** The names that lead to these excluded paths, by the folder each is in. */
internal fun Set<Path>.namesOnTheWay(): Map<Path, ExcludedNames> =
    flatMap { path -> generateSequence(path) { it.folderOrNull() }.filter { it.folderOrNull() != null } }
        .groupBy({ it.folderOrDot() }, { it.nameOrEmpty() })
        .mapValues { ExcludedNames(it.value.toSet()) }

/** The key of what is at [path] itself, or null where it has none: a system that numbers no files gives each a 0. */
internal fun WalkLookups.keyOrNull(path: Path): FileKey? = ownKeyOrNull(path)?.takeIf { it.tellsFiles() }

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

    /** Whether one of these showed that their folder heeds case, or null while none was asked. */
    private var heedsCase: Boolean? = null

    /** Whether [name], or else one of these that is there, shows that their folder heeds case. */
    fun showCaseHeeded(
        name: OsString,
        isMissing: (OsString) -> Boolean,
    ): Boolean = name.showsCaseHeeded(isMissing) ||
        heedsCase ?: names.any { !isMissing(it) && it.showsCaseHeeded(isMissing) }.also { heedsCase = it }

    /** Whether [name] is one of these. */
    operator fun contains(name: OsString): Boolean = name in names

    /**
     * The name [folder] lists [name] by, or that of the one of these it is. [listing] gives the names listed there and
     * throws where it cannot be listed. It fails too where [name] may be one of these and nothing tells.
     */
    fun listedName(
        name: OsString,
        folder: OpenFolder,
        listing: () -> FolderNames,
    ): OsString {
        val key = folder.keyOrNull(name)
        val same = if (key == null) null else sameFile(name) { folder.keyOrNull(it) == key }
        val listed = try {
            listing()
        } catch (e: Exception) {
            val isAnother = key != null && same == null && inCase(name).isEmpty() &&
                showCaseHeeded(name) { folder.isMissing(it) }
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

private fun OpenFolder.isMissing(name: OsString): Boolean = try {
    val _ = statusOf(name)
    false
} catch (e: Exception) {
    if (e.ioCause() == SystemCause.NotFound) true else throw e
}

/** Whether the folder this name is in heeds case, as it does where [isMissing] says another case of it is not there. */
private fun OsString.showsCaseHeeded(isMissing: (OsString) -> Boolean): Boolean {
    val other = inOtherCase()
    return other != this && isMissing(other)
}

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
