package com.fromwau.kern.logger

import com.fromwau.kern.result.Ok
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
        val free = listOf(256, 512, 768, 1024)
        val programs = free.map { listOf(ColdFullHeapProgram::class.java.name, "${it * 1024}") }

        val ends = outputsOf(programs, heap = "64m", limit = 30.seconds).map { output ->
            if (output == null) DID_NOT_END else if ("works\n" in output) "works" else output.takeLast(3_000)
        }

        assertEquals(free.associateWith { "works" }, free.zip(ends).toMap())
    }
}
