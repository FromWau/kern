package com.fromwau.kern.fs

import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.entry

/** The [names] a folder was listed to hold when it was [folder]. */
internal class FolderNames(
    private val folder: FileInfo,
    private val names: Set<OsString>,
) {
    private val byFold by lazy(LazyThreadSafetyMode.NONE) { names.groupBy { it.folded() } }
    private val beyondAscii by lazy(LazyThreadSafetyMode.NONE) { names.filterNot { it.isAscii() } }

    /** What [spellingOf] answered, so many links by one spelling look at the other names once. */
    private val spellings = mutableMapOf<OsString, OsString?>()

    /** Whether the folder, by now [now], still holds what it did, as far as its times tell. */
    fun isOf(now: FileInfo): Boolean = now.modifiedAt == folder.modifiedAt && now.changedAt == folder.changedAt

    operator fun contains(name: OsString): Boolean = name in names

    /**
     * The one name listed for what is in [folder] as [name], or null where none is sure to be. Only with [byEach] is
     * the key of every name asked for, or how a file reads where it has none.
     */
    fun listedAs(
        name: OsString,
        folder: FolderAsked,
        heedsCase: Boolean,
        byEach: Boolean,
    ): OsString? = when {
        name in names -> name
        !heedsCase -> spellingOf(name, folder) ?: if (byEach) shownName(name, folder) else null
        byEach -> allWithKeyOf(name, folder).singleOrNull()
        else -> null
    }

    /** Every name listed that has the key of what is in [folder] as [name], which can be a short one the system made. */
    fun allWithKeyOf(
        name: OsString,
        folder: FolderAsked,
    ): List<OsString> {
        val key = folder.keyOrNull(name) ?: return emptyList()
        return names.filter { folder.keyOrNull(it) == key }
    }

    /**
     * The names listed with the key of what is in [folder] as [name] that may be spellings of it: those that differ
     * only in case where there are any. File systems differ in what they take for one name beyond ASCII.
     */
    fun spellingsWithKeyOf(
        name: OsString,
        folder: FolderAsked,
    ): List<OsString> {
        val key = folder.keyOrNull(name) ?: return emptyList()
        val inCase = byFold[name.folded()].orEmpty().filter { folder.keyOrNull(it) == key }
        if (inCase.isNotEmpty()) return inCase
        // Between two names in ASCII only case can differ.
        return (if (name.isAscii()) beyondAscii else names).filter { folder.keyOrNull(it) == key }
    }

    /** What [mayHold] answered, so many links by one hidden name look at the listed ones once. */
    private val mayHold = mutableMapOf<OsString, Boolean>()

    /** Whether what is there as [name], which is not listed, may be listed by another name, as [mayBeOneOf] tells. */
    fun mayHold(
        name: OsString,
        folder: FolderAsked,
    ): Boolean = mayHold.getOrPut(name) { folder.mayBeOneOf(name, names) }

    /**
     * The one name listed that [name], which is not, is another spelling of: the only one that the case of ASCII
     * letters tells from it, or that has its key.
     */
    private fun spellingOf(
        name: OsString,
        folder: FolderAsked,
    ): OsString? = spellings.getOrPut(name) {
        val inCase = byFold[name.folded()]?.singleOrNull()?.takeIf { name.isAscii() && it.isAscii() }
        inCase ?: spellingsWithKeyOf(name, folder).singleOrNull()
    }

    /**
     * The one name listed for what is in [folder] as [name] where [spellingOf] tells none: the only one with its key,
     * or the only one that differs in case where no key tells, the folder ignores case and both read as one file.
     */
    private fun shownName(
        name: OsString,
        folder: FolderAsked,
    ): OsString? {
        allWithKeyOf(name, folder).let { same -> if (same.isNotEmpty()) return same.singleOrNull() }
        val inCase = byFold[name.folded()]?.singleOrNull() ?: return null
        val other = name.inOtherCase()
        val ignoresCase = other != name && folder.statusOrNull(other) != null
        if (!ignoresCase || folder.spellingsShown(name) != null) return null
        val there = folder.statusOrNull(name) ?: return null
        return inCase.takeIf { folder.statusOrNull(it)?.info?.looksLike(there.info) == true }
    }
}

/** Names already spelled in one folder, and which others there may be spellings of them. */
internal class SpelledNames {
    private val names = mutableSetOf<OsString>()
    private val byFold = mutableMapOf<String, MutableList<OsString>>()
    private val notPlain = mutableListOf<OsString>()

    /** Whether one of these may be a short name. */
    var holdsShortName = false
        private set

    fun add(name: OsString) {
        if (!names.add(name)) return
        byFold.getOrPut(name.folded()) { mutableListOf() } += name
        if (!name.isPlain()) notPlain += name
        if (name.isAscii() && name.hasTilde()) holdsShortName = true
    }

    operator fun contains(name: OsString): Boolean = name in names

    /** Those of these that [name] may be a spelling of that differs in more than case. */
    private fun beyondCase(name: OsString): Collection<OsString> = if (name.isPlain()) notPlain else names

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
        val spellings = folder.spellingsShown(name) ?: shownByThese(folder)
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
        val there = folder.statusOrNull(name) ?: return false
        return !folder.isOrLooksLikeOneOf(name, there, alike)
    }

    private fun shownByThese(folder: FolderAsked): SpellingsAre {
        val key = folder.key()
        shown?.let { (val at = first, val spellings = second) -> if (at == key) return spellings }
        val spellings = names.firstNotNullOfOrNull { folder.spellingsShown(it) } ?: SpellingsAre.Untold
        if (key != null) shown = key to spellings
        return spellings
    }
}

/**
 * Whether what is here as [name], if anything, may be what one of [others] is. A file has one size and one set of times
 * by its short name too, though each name may have a key of its own. So a name with a `~` that has a key and looks like
 * none of them is a hidden entry, as `~snapshot`. Any other name is not told so.
 */
internal fun FolderAsked.mayBeOneOf(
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

/** What two spellings of a name that differ in case are in one folder. */
private enum class SpellingsAre {
    /** Names of their own. */
    OtherFiles,

    /** One file, with one key by either, so what has another key is another file. */
    OneFile,

    /** Neither was shown, as where a system numbers one file anew by each spelling. */
    Untold,
}

/** What [name] and its other ASCII case show here, or null where it is not there, has no letter or tells neither. */
private fun FolderAsked.spellingsShown(name: OsString): SpellingsAre? {
    val other = name.inOtherCase()
    if (other == name) return null
    val key = (statusOrNull(name) ?: return null).key
    val otherKey = (statusOrNull(other) ?: return SpellingsAre.OtherFiles).key
    return SpellingsAre.OneFile.takeIf { key == otherKey && key.tellsFiles() }
}

/**
 * Whether some file system may take this for [other]: what either has in ASCII before and after all that is not has to
 * agree but for case. What is between can be read in many ways, as `ß` for `ss`, a dot or a space at the end is dropped
 * by some, and a short name says nothing.
 */
private fun OsString.mayReadAs(other: OsString): Boolean {
    if (hasTilde() || other.hasTilde()) return true
    val one = toString().trimEnd('.', ' ')
    val two = other.toString().trimEnd('.', ' ')
    fun agree(ends: (String) -> String): Boolean {
        val length = minOf(ends(one).length, ends(two).length)
        return ends(one).take(length).equals(ends(two).take(length), ignoreCase = true)
    }
    return agree { text -> text.takeWhile { it.code < 0x80 } } &&
        agree { text -> text.reversed().takeWhile { it.code < 0x80 } }
}

/** Whether some file system may take this for [other] by more than the case of ASCII letters. */
internal fun OsString.mayBeBeyondCase(other: OsString): Boolean =
    !(isPlain() && other.isPlain()) && mayReadAs(other)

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
internal fun OsString.inOtherCase(): OsString {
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

/** Whether this is in ASCII and without a `~`, so another plain name can be the same one only by its case. */
internal fun OsString.isPlain(): Boolean = isAscii() && !hasTilde()

/** Whether this may be a short name of a longer one, as `PROGRA~1` is on a file system that keeps such. */
internal fun OsString.hasTilde(): Boolean = TILDE in encodedBytes()

private const val TILDE = '~'.code.toByte()
