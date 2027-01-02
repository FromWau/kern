package com.fromwau.kern.logger

import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.jvm.JvmField

/** How many tags one config remembers the levels of. An app that makes up tags as it runs does not fill the memory. */
internal const val MAX_REMEMBERED_TAGS = 256

/** The least severe level each sink of one config takes, by the sink's place in it. */
internal class SinkLevels(
    @JvmField
    val severities: IntArray,
) {
    /** The least severe level any sink takes. */
    val lowest: Int = severities.minOrNull() ?: LogLevel.OFF.severity
}

/** The levels of [configs] for each tag, by their [SinkConfig.tags]. */
@OptIn(ExperimentalAtomicApi::class)
internal class TagLevels(configs: List<SinkConfig>) {
    private val byConfig = configs.map { LevelsByTag(it) }
    private val tags = configs.flatMap { it.tags.keys }.distinct().toTypedArray()

    /** The least severe level each sink takes for any tag. */
    val leastSevere: SinkLevels = levelsWith { index ->
        configs[index].leastSevere
    }

    private val untagged = levelsWith { index -> configs[index].level.severity }

    // Of the tags that a config names, by their place in tags.
    private val byTag = Array(tags.size) { tag -> levelsWith { byConfig[it].severityOf(tags[tag]) } }

    /** What entries that found no room count in. */
    val noRoom = NoRoomCounts(leastSevere)

    // Copied for each tag added, so a log call reads it without a lock.
    private val remembered = AtomicReference(emptyMap<String, SinkLevels>())

    fun of(tag: String): SinkLevels {
        // Spares each log call the look at its tag.
        if (tags.isEmpty()) return untagged
        val known = remembered.load()
        known[tag]?.let { return it }
        // The longest tag named that covers this one decides for every sink: any other that does covers that one too.
        val named = tags.longestCovering(tag)
        val levels = if (named < 0) untagged else byTag[named]
        // Another thread adding a tag right now wins, and this one is looked up again at its next entry.
        if (known.size < MAX_REMEMBERED_TAGS) {
            val _ = remembered.compareAndSet(known, known + (tag to levels))
        }
        return levels
    }

    private fun levelsWith(severityAt: (Int) -> Int) = SinkLevels(IntArray(byConfig.size) { severityAt(it) })
}

/** The levels of [config], laid out to be looked up without making an object. */
private class LevelsByTag(private val config: SinkConfig) {
    private val tags = config.tags.keys.toTypedArray()
    private val severities = IntArray(tags.size) { config.tags.getValue(tags[it]).severity }

    /** The level of the longest tag that covers [tag], or else the one for every tag. */
    fun severityOf(tag: String): Int {
        val named = tags.longestCovering(tag)
        return if (named < 0) config.level.severity else severities[named]
    }
}

/** The place of the longest of these tags that covers [tag]; -1 for none. Makes no object, as the heap may be full. */
private fun Array<String>.longestCovering(tag: String): Int {
    var longest = -1
    var index = 0
    while (index < size) {
        if ((longest < 0 || this[index].length > this[longest].length) && tag.isCoveredBy(this[index])) longest = index
        index++
    }
    return longest
}

/** The severity of the least severe level that a sink with these settings takes for any tag. */
internal val SinkConfig.leastSevere: Int
    get() = (tags.values + level).minOf { it.severity }

/** These settings with a copy of their tags, which nothing changes any more. */
internal fun SinkConfig.withOwnTags(): SinkConfig = copy(tags = tags.toMap())

/** Whether this tag is empty or has nothing before, between or after its dots, as `net.` does. */
internal fun String.hasEmptyPart(): Boolean = split('.').any { it.isEmpty() }

private fun String.isCoveredBy(tag: String): Boolean =
    startsWith(tag) && (length == tag.length || this[tag.length] == '.')
