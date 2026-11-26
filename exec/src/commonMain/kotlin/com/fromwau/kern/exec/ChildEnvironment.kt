package com.fromwau.kern.exec

import com.fromwau.kern.env.EnvironmentEntry
import com.fromwau.kern.env.firstOfEachName
import com.fromwau.kern.env.splitEntry
import com.fromwau.kern.text.encodeUtf8

/**
 * The child's entries: [inherited], this process's own `NAME=value` entries as the bytes it holds, changed as
 * [environment] says. Inherited names and values stay bytes, since one that is not UTF-8 would not survive a round
 * trip through a String; for a name set twice the first counts, as `getenv` reads it.
 */
internal fun childEnvironment(
    environment: Environment,
    inherited: () -> List<ByteArray>,
): List<EnvironmentEntry> = when (environment) {
    Environment.Inherit -> inheritedEntries(inherited())
    is Environment.InheritWith -> {
        val changed = (environment.set.keys + environment.unset).map { it.encodeUtf8() }
        // A name in both set and unset is removed, as InheritWith promises.
        inheritedEntries(inherited()).filter { entry -> changed.none { it.contentEquals(entry.name) } } +
            environment.set.filterKeys { it !in environment.unset }.asEntries()
    }
    is Environment.Exactly -> environment.variables.asEntries()
}

/** The value of the variable [name] among these entries, or null when none has that name. */
internal fun List<EnvironmentEntry>.valueOf(name: String): ByteArray? {
    val key = name.encodeUtf8()
    return firstOrNull { it.name.contentEquals(key) }?.value
}

/** [entries] as the `NAME=value` byte strings a process starts with. */
internal fun environmentEntries(entries: List<EnvironmentEntry>): List<ByteArray> =
    entries.map { it.name + '='.code.toByte() + it.value }

private fun inheritedEntries(entries: List<ByteArray>): List<EnvironmentEntry> =
    entries.mapNotNull(::splitEntry).firstOfEachName()

private fun Map<String, String>.asEntries(): List<EnvironmentEntry> =
    map { (name, value) -> EnvironmentEntry(name.encodeUtf8(), value.encodeUtf8()) }
