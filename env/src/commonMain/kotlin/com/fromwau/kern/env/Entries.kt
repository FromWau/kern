package com.fromwau.kern.env

import com.fromwau.kern.text.InternalKernApi
import com.fromwau.kern.text.decodeUtf8
import com.fromwau.kern.text.wellFormed

/** Why a name cannot name an environment variable. */
public enum class NameProblem {
    /** The name is empty. */
    Empty,

    /** `=` ends a name in an entry. */
    HoldsEquals,

    /** NUL ends the C string an entry is. */
    HoldsNul,

    /** UTF-8 would turn it into U+FFFD, and so into another name. */
    UnpairedSurrogate,
}

/** Why [name] cannot name a variable, or null when it can: kern's one rule for a variable's name. */
@InternalKernApi
public fun nameProblemOf(name: String): NameProblem? = when {
    name.isEmpty() -> NameProblem.Empty
    '=' in name -> NameProblem.HoldsEquals
    '\u0000' in name -> NameProblem.HoldsNul
    name.wellFormed() != name -> NameProblem.UnpairedSurrogate
    else -> null
}

/** A `NAME=value` entry as the bytes a process holds it. */
@InternalKernApi
public class EnvironmentEntry(
    public val name: ByteArray,
    public val value: ByteArray,
)

/**
 * [entry] split at its first `=`, name and value as bytes, or null when it has no name, as Windows' hidden per-drive
 * entries such as `=C:` have none.
 */
@InternalKernApi
public fun splitEntry(entry: ByteArray): EnvironmentEntry? {
    val separator = entry.indexOf('='.code.toByte())
    if (separator <= 0) return null
    return EnvironmentEntry(entry.copyOfRange(0, separator), entry.copyOfRange(separator + 1, entry.size))
}

/** These entries with only the first of a name set twice, as `getenv` reads it; names compare as bytes. */
@InternalKernApi
public fun List<EnvironmentEntry>.firstOfEachName(): List<EnvironmentEntry> {
    val seen = HashSet<String>()
    return filter { seen.add(it.name.asKey()) }
}

// One char per byte, so two names are equal as keys exactly when their bytes are.
private fun ByteArray.asKey(): String = CharArray(size) { (this[it].toInt() and 0xFF).toChar() }.concatToString()

/**
 * Adds the `NAME=value` [entry], split at its first `=`, unless its name is empty or already here: for a name set
 * twice the first counts, as `getenv` reads it. Windows' hidden per-drive entries, named like `=C:`, have an empty
 * name by this rule.
 */
internal fun MutableMap<String, String>.putEntry(entry: String) {
    val separator = entry.indexOf('=')
    if (separator <= 0) return
    val name = entry.substring(0, separator)
    if (name !in this) this[name] = entry.substring(separator + 1)
}

/**
 * [putEntry] for an entry as bytes, the value decoded as UTF-8 with U+FFFD for what is not. An entry whose name is not
 * UTF-8 is skipped: no `String` could name it to `getenv`, so `get` could never read it.
 */
internal fun MutableMap<String, String>.putEntry(entry: ByteArray) {
    putEntry(splitEntry(entry) ?: return)
}

/** [putEntry] for an entry already split by [splitEntry]. */
internal fun MutableMap<String, String>.putEntry(entry: EnvironmentEntry) {
    val name = entry.utf8Name() ?: return
    if (name !in this) this[name] = entry.value.decodeUtf8()
}

/** The `NAME=value` entries of [block] that have a name, each ending in a NUL as an environment block packs them. */
internal fun entriesOf(block: ByteArray): List<EnvironmentEntry> {
    val entries = ArrayList<EnvironmentEntry>()
    var start = 0
    for (end in block.indices) {
        if (block[end] != 0.toByte()) continue
        splitEntry(block.copyOfRange(start, end))?.let { entries += it }
        start = end + 1
    }
    return entries
}

/** This entry's name as UTF-8, or null when its bytes are not UTF-8. */
internal fun EnvironmentEntry.utf8Name(): String? {
    val decoded = name.decodeUtf8()
    return decoded.takeIf { it.encodeToByteArray().contentEquals(name) }
}

/** Whether [name] can name a variable, by [nameProblemOf]'s rule. */
internal fun isVariableName(name: String): Boolean = nameProblemOf(name) == null

/**
 * These variables without the names [isVariableName] refuses, such as Windows' hidden `=C:`, never set by `get`; this
 * same map when it holds none, so a read-only one stays read-only.
 */
internal fun Map<String, String>.named(): Map<String, String> =
    if (keys.all(::isVariableName)) this else filterKeys(::isVariableName)
