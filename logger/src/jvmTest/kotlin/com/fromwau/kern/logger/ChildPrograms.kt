package com.fromwau.kern.logger

import com.fromwau.kern.test.support.javaCommand
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.time.Duration

internal const val DID_NOT_END = "the program did not end"

/**
 * A stack for a thread on which the first use of a logger has room to have another thread load it, and too little to
 * load it there. On x64, Windows gives it 128 KB, of which the JVM keeps up to 48 to itself. Elsewhere the JVM raises
 * it to about 136 KB there and keeps 96.
 */
internal const val SHORT_STACK = 100_000L

/**
 * Runs [programs], each a main class and its arguments, side by side in JVMs of their own with [jvmArgs] and at most
 * [heap] of memory. Returns what each printed, in the same order and with `\n` as its line break, or null for one that
 * had to be ended after [limit].
 */
internal fun outputsOf(
    programs: List<List<String>>,
    heap: String,
    limit: Duration,
    withStandardError: Boolean = true,
    jvmArgs: List<String> = emptyList(),
): List<String?> {
    val children = programs.map { program ->
        val output = File.createTempFile("kern-logger", ".txt")
        val arguments = program.drop(1).toTypedArray()
        val builder = ProcessBuilder(javaCommand(program.first(), *arguments, jvmArgs = jvmArgs + "-Xmx$heap"))
            .redirectOutput(output)
        val _ = if (withStandardError) {
            builder.redirectErrorStream(true)
        } else {
            builder.redirectError(ProcessBuilder.Redirect.DISCARD)
        }
        builder.start() to output
    }
    return try {
        children.map { (val child = first, val output = second) ->
            if (!child.waitFor(limit.inWholeMilliseconds, TimeUnit.MILLISECONDS)) return@map null
            output.readText().replace(System.lineSeparator(), "\n").ifBlank { "nothing, exit ${child.exitValue()}" }
        }
    } finally {
        children.forEach { (val child = first, val output = second) ->
            val _ = child.destroyForcibly()
            val _ = output.delete()
        }
    }
}
