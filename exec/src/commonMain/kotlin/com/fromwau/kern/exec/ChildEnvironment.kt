package com.fromwau.kern.exec

import com.fromwau.kern.env.EnvironmentEntry
import com.fromwau.kern.env.firstOfEachName
import com.fromwau.kern.env.splitEntry
import com.fromwau.kern.path.OsString
import com.fromwau.kern.text.encodeUtf8

/** One entry of a child's environment. */
internal sealed interface ChildEntry {
    /** A `NAME=value` entry. */
    class Variable(val entry: EnvironmentEntry) : ChildEntry

    /** An inherited entry with no `=` or an empty name, passed on as the bytes this process holds. */
    class Unsplit(val bytes: ByteArray) : ChildEntry
}

/**
 * The child's entries: [inherited], this process's own entries as the bytes it holds, changed as [environment] says.
 * Inherited names and values stay bytes, since one that is not UTF-8 would not survive a round trip through a String;
 * for a name set twice the first counts, as `getenv` reads it. An inherited entry that names no variable stays in its
 * place, and no name set or unset matches it.
 */
internal fun childEnvironment(
    environment: Environment,
    inherited: () -> List<ByteArray>,
): List<ChildEntry> = when (environment) {
    Environment.Inherit -> inheritedEntries(inherited())
    is Environment.InheritWith -> {
        val changed = (environment.set.keys + environment.unset).map { it.encodeUtf8() }
        // A name in both set and unset is removed, as InheritWith promises.
        inheritedEntries(inherited()).filter { entry ->
            entry !is ChildEntry.Variable || changed.none { it.contentEquals(entry.entry.name) }
        } + environment.set.filterKeys { it !in environment.unset }.asEntries()
    }
    is Environment.Exactly -> environment.variables.asEntries()
}

/** The value of the variable [name] among these entries, or null when none has that name. */
internal fun List<ChildEntry>.valueOf(name: String): ByteArray? {
    val key = name.encodeUtf8()
    return filterIsInstance<ChildEntry.Variable>().firstOrNull { it.entry.name.contentEquals(key) }?.entry?.value
}

/** [entries] as the byte strings a process starts with. */
internal fun environmentEntries(entries: List<ChildEntry>): List<ByteArray> = entries.map {
    when (it) {
        is ChildEntry.Variable -> it.entry.name + '='.code.toByte() + it.entry.value
        is ChildEntry.Unsplit -> it.bytes
    }
}

/** [entries] in their order: an entry that names no variable kept whole, the rest split, a name set twice once. */
private fun inheritedEntries(entries: List<ByteArray>): List<ChildEntry> {
    val split = entries.map { SplitEntry(bytes = it, entry = splitEntry(it)) }
    // EnvironmentEntry compares by identity, so this holds exactly the entries firstOfEachName kept.
    val kept = split.mapNotNull { it.entry }.firstOfEachName().toHashSet()
    return split.mapNotNull { (val bytes, val entry) ->
        when (entry) {
            null -> ChildEntry.Unsplit(bytes)
            in kept -> ChildEntry.Variable(entry)
            else -> null
        }
    }
}

/** An inherited entry's [bytes], and the variable they name, or null when they name none. */
private class SplitEntry(val bytes: ByteArray, val entry: EnvironmentEntry?)

private fun Map<String, OsString>.asEntries(): List<ChildEntry> =
    map { (val name = key, val value) ->
        ChildEntry.Variable(EnvironmentEntry(name.encodeUtf8(), value.encodedBytes()))
    }
