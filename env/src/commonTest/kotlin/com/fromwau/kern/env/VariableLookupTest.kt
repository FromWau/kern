package com.fromwau.kern.env

import com.fromwau.kern.host.HostOs
import com.fromwau.kern.path.OsString
import kotlin.test.Test
import kotlin.test.assertEquals

class VariableLookupTest {
    private val stored = variables(
        "Path" to "first",
        "PATH" to "second",
        "KERN_É" to "accented",
        "STRASSE" to "street",
        "K" to "kelvin",
        "İ" to "dotted",
    )

    private fun variables(vararg entries: Pair<String, String>): Map<OsString, OsString> =
        entries.associateTo(LinkedHashMap()) { OsString(it.first) to OsString(it.second) }

    private fun exact(name: String): OsString? = stored[OsString(name)]

    private fun lookUp(
        name: String,
        host: HostOs,
    ): String? = variableNamed(name, host, exact = ::exact, all = { stored })?.toString()

    @Test
    fun `on a Windows host a name matches in any case and the first stored spelling wins`() {
        assertEquals(
            listOf("first", "first", "first"),
            listOf("path", "PATH", "pAtH").map { lookUp(it, HostOs.Windows) },
        )
    }

    @Test
    fun `on a Windows host a non-ASCII letter matches its simple uppercase`() {
        assertEquals("accented", lookUp("kern_é", HostOs.Windows))
    }

    @Test
    fun `on a Windows host a letter matches only through its one-to-one uppercase`() {
        // ß uppercases in full to SS, while k and i are what the Kelvin sign and dotted I lowercase to: Windows'
        // uppercase table maps each to one unit and none of them to the other.
        assertEquals(
            listOf(null, null, null),
            listOf("straße", "k", "i").map { lookUp(it, HostOs.Windows) },
        )
    }

    @Test
    fun `on every other host a name matches exactly through the platform lookup alone`() {
        val exactOnly = { name: String -> variableNamed(name, HostOs.Linux, ::exact) { error("listed") }?.toString() }
        assertEquals(listOf("first", "second", null), listOf("Path", "PATH", "path").map(exactOnly))
    }

    // Built from its code: Kotlin/JS may write a lone surrogate in a string literal into its output as `?`.
    @Test
    fun `a name holding a lone surrogate is found by its units on either host`() {
        val name = "KERN_" + Char(0xD800)
        val lone = variables(name to "lone", "KERN_\uFFFD" to "replaced")
        for (host in listOf(HostOs.Windows, HostOs.Linux)) {
            val found = variableNamed(name, host, { lone[OsString(it.replace(Char(0xD800), '\uFFFD'))] }) { lone }
            assertEquals(OsString("lone"), found, "$host")
        }
    }

    @Test
    fun `a name that is empty or holds an equals sign is never set on either host`() {
        val withEquals = variables("A=B" to "x", "" to "y")
        for (host in listOf(HostOs.Windows, HostOs.Linux)) {
            assertEquals(
                listOf(null, null),
                listOf("A=B", "").map { name ->
                    variableNamed(name, host, { withEquals[OsString(it)] }) { withEquals }
                },
            )
        }
    }
}
