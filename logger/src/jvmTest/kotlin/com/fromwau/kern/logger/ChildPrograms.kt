package com.fromwau.kern.logger

import com.fromwau.kern.test.support.javaCommand
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.time.Duration

internal const val DID_NOT_END = "the program did not end"

/**
 * Runs [programs], each a main class and its arguments, side by side in JVMs of their own with at most [heap] of memory.
 * Returns what each printed, in the same order, or null for one that had to be ended after [limit].
 */
internal fun outputsOf(
    programs: List<List<String>>,
    heap: String,
    limit: Duration,
    withStandardError: Boolean = true,
): List<String?> {
    val children = programs.map { program ->
        val output = File.createTempFile("kern-logger", ".txt")
        val arguments = program.drop(1).toTypedArray()
        val builder = ProcessBuilder(javaCommand(program.first(), *arguments, jvmArgs = listOf("-Xmx$heap")))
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
            output.readText().ifBlank { "nothing, exit ${child.exitValue()}" }
        }
    } finally {
        children.forEach { (val child = first, val output = second) ->
            val _ = child.destroyForcibly()
            val _ = output.delete()
        }
    }
}
