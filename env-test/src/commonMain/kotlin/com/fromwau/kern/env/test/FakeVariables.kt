package com.fromwau.kern.env.test

import com.fromwau.kern.env.Variables
import com.fromwau.kern.path.OsString

/**
 * [Variables] that hold exactly [variables], for a test of code that reads the environment. It answers for every name
 * in the map as given, an empty name and names holding `=` or NUL too, which `SystemVariables` never sets. Names are
 * matched exactly, whatever the host.
 *
 * ```kotlin
 * assertEquals("de_AT.UTF-8", locale(FakeVariables(mapOf("LANG" to "de_AT.UTF-8"))))
 * ```
 *
 * [FakeVariables.ofOs] takes values that are not text, such as a POSIX value whose bytes are not UTF-8.
 */
public class FakeVariables private constructor(entries: List<Pair<OsString, OsString>>) : Variables {
    /** Variables whose names and values are [variables]'s text. */
    public constructor(variables: Map<String, String> = emptyMap()) :
        this(variables.map { OsString(it.key) to OsString(it.value) })

    private val variables = entries.toMap()

    override fun getOs(name: String): OsString? = variables[OsString(name)]

    override fun allOs(): Map<OsString, OsString> = variables.toMap()

    public companion object {
        /** Variables that hold exactly [variables], as the system would hold them. */
        public fun ofOs(variables: Map<OsString, OsString>): FakeVariables = FakeVariables(variables.toList())
    }
}
