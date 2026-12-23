package com.fromwau.kern.logger

import com.fromwau.kern.result.Ok
import com.fromwau.kern.test.support.javaCommand
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds

/** A program that first uses [Log] on a full heap, lets go of the heap, and says whether [Log] works then. */
internal object ColdFullHeapProgram {
    private const val LARGEST = 65_536

    @Volatile
    private var isWritten = false

    @JvmStatic
    fun main(args: Array<String>) {
        val bytesFree = args.single().toInt()
        val held = arrayOfNulls<ByteArray>(400_000)
        var size = 0
        // The last few bytes too: a loop over the sizes would need an iterator, which a full heap has no room for.
        var bytes = LARGEST
        while (bytes >= 16) {
            try {
                while (size < held.size) {
                    held[size] = ByteArray(bytes)
                    size++
                }
            } catch (_: OutOfMemoryError) {
            }
            bytes /= 16
        }
        repeat(bytesFree / LARGEST) { held[it] = null }
        try {
            Log.tag("app").i { "full" }
        } catch (_: OutOfMemoryError) {
        }
        while (size > 0) held[--size] = null

        val sink = LogSink("counting") { entry, _ ->
            if (entry.message == "after") isWritten = true
            Ok(Unit)
        }
        val _ = Log.configure { LoggerConfig(listOf(ConfiguredSink(sink))) }
        Log.tag("app").i { "after" }
        val _ = Log.flush(5.seconds)
        println(if (isWritten) "works" else "wrote nothing")
        exitProcess(0)
    }
}

class ColdFullHeapJvmTest {
    @Test
    fun `a full heap at the first use of Log leaves it usable`() {
        // About as much as the loading needs, so that it fails in one class or another.
        val children = listOf(256, 512, 768, 1024).associateWith { free ->
            val output = File.createTempFile("kern-logger", ".txt")
            val command = javaCommand(ColdFullHeapProgram::class, "${free * 1024}", jvmArgs = listOf("-Xmx64m"))
            val child = ProcessBuilder(command).redirectErrorStream(true).redirectOutput(output).start()
            child to output
        }
        try {
            val ends = children.mapValues { entry ->
                (val child = first, val output = second) = entry.value
                if (!child.waitFor(30, TimeUnit.SECONDS)) return@mapValues "the program did not end"
                output.readText().let { text -> if ("works\n" in text) "works" else text.takeLast(3_000) }
            }
            assertEquals(children.mapValues { "works" }, ends)
        } finally {
            children.values.forEach { (val child = first, val output = second) ->
                val _ = child.destroyForcibly()
                val _ = output.delete()
            }
        }
    }
}
