package com.fromwau.kern.logger

import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.jvm.JvmField

/** How many tags one config remembers the levels of. An app that makes up tags as it runs does not fill the memory. */
internal const val MAX_REMEMBERED_TAGS = 256

/**
 * The least severe level each sink of one config takes, by the sink's place in it.
 *
 * @param counters where each sink counts what had no room.
 */
internal class SinkLevels(
    @JvmField
    val severities: IntArray,
    counters: List<IntArray>,
) {
    /** What an entry counts in that these levels let through and that finds no room. */
    val noRoom: NoRoomCounts = noRoomCounts(severities, counters)

    /** The least severe level any sink takes. */
    val lowest: Int = severities.minOrNull() ?: LogLevel.OFF.severity
}

/** The levels of [configs] for each tag, by their [SinkConfig.tags], with the [counters] of their sinks. */
@OptIn(ExperimentalAtomicApi::class)
internal class TagLevels(private val configs: List<SinkConfig>, private val counters: List<IntArray>) {
    /** The least severe level each sink takes for any tag. */
    val leastSevere = SinkLevels(
        IntArray(configs.size) { index ->
            val config = configs[index]
            (config.tags.values + config.level).minOf { it.severity }
        },
        counters,
    )

    private val byConfig = configs.map { LevelsByTag(it) }

    // Copied for each tag added, so a log call reads it without a lock.
    private val remembered = AtomicReference(emptyMap<String, SinkLevels>())

    fun of(tag: String): SinkLevels {
        val known = remembered.load()
        known[tag]?.let { return it }
        val levels = SinkLevels(IntArray(configs.size) { severityOf(it, tag) }, counters)
        // Another thread adding a tag right now wins, and this one is worked out again at its next entry.
        if (known.size < MAX_REMEMBERED_TAGS) {
            val _ = remembered.compareAndSet(known, known + (tag to levels))
        }
        return levels
    }

    /** The least severe level the sink at [index] takes for [tag]. Makes no object, as the heap may be full. */
    fun severityOf(index: Int, tag: String): Int = byConfig[index].severityOf(tag)
}

/** The levels of [config], laid out to be looked up without making an object. */
private class LevelsByTag(private val config: SinkConfig) {
    private val tags = config.tags.keys.toTypedArray()
    private val severities = IntArray(tags.size) { config.tags.getValue(tags[it]).severity }

    /** The level of the longest tag that covers [tag], or else the one for every tag. */
    fun severityOf(tag: String): Int {
        var severity = config.level.severity
        var longest = -1
        var index = 0
        while (index < tags.size) {
            val covering = tags[index]
            if (covering.length > longest && tag.isCoveredBy(covering)) {
                severity = severities[index]
                longest = covering.length
            }
            index++
        }
        return severity
    }
}

/** These settings with a copy of their tags, which nothing changes any more. */
internal fun SinkConfig.withOwnTags(): SinkConfig = copy(tags = tags.toMap())

/** Whether this tag is empty or has nothing before, between or after its dots, as `net.` does. */
internal fun String.hasEmptyPart(): Boolean = split('.').any { it.isEmpty() }

private fun String.isCoveredBy(tag: String): Boolean =
    startsWith(tag) && (length == tag.length || this[tag.length] == '.')
