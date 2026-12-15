package com.fromwau.kern.env

import com.fromwau.kern.path.OsString

/**
 * [Variables] that hold exactly [variables]: an environment that came from somewhere else, such as a client's
 * environment received over a socket and handed to code that takes a [Variables], or the one a test chooses. It
 * answers for every name in the map as given, an empty name and names holding `=` or NUL too, which `SystemVariables`
 * never sets. Names are matched exactly, whatever the host.
 *
 * ```kotlin
 * assertEquals("de_AT.UTF-8", locale(MapVariables(mapOf("LANG" to "de_AT.UTF-8"))))
 * ```
 *
 * [MapVariables.ofOs] takes values that are not text, such as a POSIX value whose bytes are not UTF-8.
 */
public class MapVariables private constructor(entries: List<Pair<OsString, OsString>>) : Variables {
    /** Variables whose names and values are [variables]'s text. */
    public constructor(variables: Map<String, String> = emptyMap()) :
        this(variables.map { OsString(it.key) to OsString(it.value) })

    private val variables = entries.toMap()

    override fun getOs(name: String): OsString? = variables[OsString(name)]

    override fun allOs(): Map<OsString, OsString> = variables.toMap()

    /** Equal to another [MapVariables] that holds the same entries, as two maps of them are. */
    override fun equals(other: Any?): Boolean = other is MapVariables && variables == other.variables

    override fun hashCode(): Int = variables.hashCode()

    public companion object {
        /** Variables that hold exactly [variables], as the system would hold them. */
        public fun ofOs(variables: Map<OsString, OsString>): MapVariables = MapVariables(variables.toList())
    }
}
