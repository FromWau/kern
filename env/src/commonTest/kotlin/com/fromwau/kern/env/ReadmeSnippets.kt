package com.fromwau.kern.env

import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.getOrElse
import com.fromwau.kern.result.getOrNull
import kotlin.test.Test
import kotlin.test.assertEquals

// The README's samples, run so they keep matching the API.
class ReadmeSnippets {
    private fun locale(variables: Variables): String? =
        variables["LC_ALL"].getOrNull() ?: variables["LANG"].getOrNull()

    // The quick start's main, renamed so that this file declares no entry point.
    private fun quickStartMain() {
        println("locale: ${locale(SystemVariables) ?: "not set"}")
        val home: Path? = SystemVariables.getOs("HOME")?.let(::Path)
        println("home: $home")
        val everything: Map<OsString, OsString> = SystemVariables.allOs()
        println("${everything.size} variables are set")
    }

    @Test
    fun `the quick start prints the locale the home and how many variables are set`() {
        quickStartMain()
    }

    @Test
    fun `the map variables sample reads the received locale`() {
        val received = MapVariables(mapOf("LANG" to "de_AT.UTF-8"))

        assertEquals("de_AT.UTF-8", locale(received))
    }

    @Test
    fun `the working directory sample falls back to the relative folder`() {
        val folder: Path = workingDirectory().getOrElse { Path(".") }
        println("working directory: $folder")
    }
}
