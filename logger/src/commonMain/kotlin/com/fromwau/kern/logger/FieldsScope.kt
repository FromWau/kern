package com.fromwau.kern.logger

/**
 * What the block of [TaggedLogger.fields] adds its fields to:
 *
 * ```kotlin
 * val log = Log.tag("Checkout").fields {
 *     "user" to session.user
 *     if (session.isTest) "test" to true
 *     putAll(requestValues())
 * }
 * ```
 *
 * A key added twice keeps its last value. For a [Pair] in the block, such as a field of an entry the block itself logs,
 * write `Pair("cached", true)`, since [to] adds a field here, inside a `listOf` too.
 */
public class FieldsScope internal constructor() {
    internal val added = mutableMapOf<String, Any?>()

    /** Adds the field [value] under this key. Unlike the standard library's `to` it makes no [Pair]. */
    public infix fun String.to(value: Any?) {
        added[this] = value
    }

    /** Adds all of [fields], as they are now: you may change the map later. */
    public fun putAll(fields: Map<String, Any?>) {
        added.putAll(fields)
    }
}
