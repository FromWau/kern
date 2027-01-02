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

private const val MOST_OF_ERRORS = 500

private val noRoomWarning =
    Regex("""\S+ WARN +kern\.logger - may have lost entries, as the stack or the memory was full no_room=true""")

/**
 * This output of a program without the warnings that entries may be lost. The console sink that each logger begins with
 * writes one where a log call finds the stack full before that sink, once replaced, is closed.
 */
internal fun String.withoutNoRoomWarnings(): String =
    split("\n").filterNot(noRoomWarning::matches).joinToString("\n")

private data class Child(val process: Process, val output: File, val errors: File)

/**
 * Runs [programs], each a main class and its arguments, side by side in JVMs of their own with [jvmArgs] and at most
 * [heap] of memory. Returns what each printed, in the same order and with `\n` as its line break, or null for one that
 * had to be ended after [limit]. One that printed nothing gives its exit code and the start of its standard error.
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
        val errors = File.createTempFile("kern-logger", ".err")
        val arguments = program.drop(1).toTypedArray()
        val builder = ProcessBuilder(javaCommand(program.first(), *arguments, jvmArgs = jvmArgs + "-Xmx$heap"))
            .redirectOutput(output)
        val _ = if (withStandardError) {
            builder.redirectErrorStream(true)
        } else {
            builder.redirectError(errors)
        }
        Child(builder.start(), output, errors)
    }
    return try {
        children.map { (val process, val output, val errors) ->
            if (!process.waitFor(limit.inWholeMilliseconds, TimeUnit.MILLISECONDS)) return@map null
            output.readText().replace(System.lineSeparator(), "\n").ifBlank {
                "nothing, exit ${process.exitValue()}: ${errors.readText().trim().take(MOST_OF_ERRORS)}"
            }
        }
    } finally {
        children.forEach { (val process, val output, val errors) ->
            val _ = process.destroyForcibly()
            val _ = output.delete()
            val _ = errors.delete()
        }
    }
}
