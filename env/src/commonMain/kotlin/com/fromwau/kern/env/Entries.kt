package com.fromwau.kern.env

import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.fromSystemBytes
import com.fromwau.kern.path.toCBytesOrNull
import com.fromwau.kern.text.InternalKernApi
import com.fromwau.kern.text.hasUnpairedSurrogate

/** Why a name cannot name an environment variable. */
public enum class NameProblem {
    /** The name is empty. */
    Empty,

    /** `=` ends a name in an entry. */
    HoldsEquals,

    /** NUL ends the C string an entry is. */
    HoldsNul,

    /** Half of a surrogate pair on its own: not valid UTF-8, so other programs could not read the name. */
    UnpairedSurrogate,
}

/** Why [name] cannot name a variable, or null when it can: kern's one rule for a variable's name. */
@InternalKernApi
public fun nameProblemOf(name: String): NameProblem? = when {
    name.isEmpty() -> NameProblem.Empty
    '=' in name -> NameProblem.HoldsEquals
    '\u0000' in name -> NameProblem.HoldsNul
    name.hasUnpairedSurrogate() -> NameProblem.UnpairedSurrogate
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
 * name by this rule. For the platforms that hand over each entry as text, lone surrogates kept.
 */
internal fun MutableMap<OsString, OsString>.putEntry(entry: String) {
    val separator = entry.indexOf('=')
    if (separator <= 0) return
    putFirst(OsString(entry.substring(0, separator)), OsString(entry.substring(separator + 1)))
}

/** [putEntry] for an entry as bytes. */
internal fun MutableMap<OsString, OsString>.putEntry(entry: ByteArray) {
    putEntry(splitEntry(entry) ?: return)
}

/** [putEntry] for an entry already split by [splitEntry]. */
internal fun MutableMap<OsString, OsString>.putEntry(entry: EnvironmentEntry) {
    putFirst(OsString.fromSystemBytes(entry.name), OsString.fromSystemBytes(entry.value))
}

private fun <K, V> MutableMap<K, V>.putFirst(
    key: K,
    value: V,
) {
    if (key !in this) this[key] = value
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

/**
 * These variables without the names no lookup reads, empty or holding `=` or NUL, such as Windows' hidden `=C:`, as a
 * map that cannot be changed, so no caller changes what another reads.
 */
internal fun Map<OsString, OsString>.named(): Map<OsString, OsString> =
    ReadOnlyMap(if (keys.all(OsString::isVariableName)) this else filterKeys(OsString::isVariableName))

/** [map] seen through [Map] alone: a cast to [MutableMap] fails, and on the JVM a change throws. */
private class ReadOnlyMap<K, V>(
    private val map: Map<K, V>,
) : Map<K, V> by map {
    override fun equals(other: Any?): Boolean = map == other

    override fun hashCode(): Int = map.hashCode()

    override fun toString(): String = map.toString()
}

private fun OsString.isVariableName(): Boolean {
    val units = encodedBytes()
    return units.isNotEmpty() && EQUALS !in units && toCBytesOrNull() != null
}

private const val EQUALS = '='.code.toByte()
