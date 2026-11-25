package com.fromwau.kern.env.test

import com.fromwau.kern.env.Variables

/**
 * [Variables] that hold exactly [variables], for a test of code that reads the environment. It answers for every name
 * in the map as given, an empty name and names holding `=` or NUL too, which `SystemVariables` never sets.
 *
 * ```kotlin
 * assertEquals("de_AT.UTF-8", locale(FakeVariables(mapOf("LANG" to "de_AT.UTF-8"))))
 * ```
 */
public class FakeVariables(variables: Map<String, String> = emptyMap()) : Variables {
    private val variables = variables.toMap()

    override fun get(name: String): String? = variables[name]

    override fun all(): Map<String, String> = variables.toMap()
}
