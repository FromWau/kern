package com.fromwau.kern.env

import com.fromwau.kern.result.getOrElse
import kotlinx.io.files.Path
import kotlin.test.Test

// The README's samples, run so they keep matching the API.
class ReadmeSnippets {
    private fun locale(variables: Variables): String? = variables["LC_ALL"] ?: variables["LANG"]

    // The quick start's main, renamed so that this file declares no entry point.
    private fun quickStartMain() {
        println("locale: ${locale(SystemVariables) ?: "not set"}")
        val everything: Map<String, String> = SystemVariables.all()
        println("${everything.size} variables are set")
    }

    @Test
    fun `the quick start prints the locale and how many variables are set`() {
        quickStartMain()
    }

    @Test
    fun `the working directory sample falls back to the relative folder`() {
        val folder: Path = workingDirectory().getOrElse { Path(".") }
        println("working directory: $folder")
    }
}
