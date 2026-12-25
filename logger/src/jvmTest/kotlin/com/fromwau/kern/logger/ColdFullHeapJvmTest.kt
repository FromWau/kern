@file:OptIn(ExperimentalAtomicApi::class)

package com.fromwau.kern.logger

import com.fromwau.kern.result.Ok
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.system.exitProcess
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds

/**
 * A program that makes [Log] on a full heap, or only logs and flushes there, lets go of the heap, and says whether
 * [Log] works then.
 */
internal object ColdFullHeapProgram {
    private const val LARGEST = 65_536

    private val isWritten = AtomicBoolean(false)

    @JvmStatic
    fun main(args: Array<String>) {
        val bytesFree = args[1].toInt()
        val timeout = 5.seconds
        if (args[0] == "made") {
            val _ = Log
        }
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
            val _ = Log.flush(timeout)
        } catch (_: OutOfMemoryError) {
        }
        while (size > 0) held[--size] = null
        // On a slow machine Log may still be loading on a thread of its own. When both threads run out of memory at once,
        // G1 can refuse this one's next allocation too, though the heap is free by then.
        System.gc()

        val sink = LogSink("counting") { entry, _ ->
            if (entry.message == "after") isWritten.store(true)
            Ok(Unit)
        }
        val _ = Log.configure { LoggerConfig(listOf(ConfiguredSink(sink))) }
        Log.tag("app").i { "after" }
        val _ = Log.flush(timeout)
        println(if (isWritten.load()) "works" else "wrote nothing")
        exitProcess(0)
    }
}

class ColdFullHeapJvmTest {
    /** What programs that use [Log] as [kind] says end with, for each number of KB left free. */
    private fun endsOf(
        kind: String,
        free: List<Int>,
    ): Map<Int, String> {
        val programs = free.map { listOf(ColdFullHeapProgram::class.java.name, kind, "${it * 1024}") }
        val ends = outputsOf(programs, heap = "64m", limit = 30.seconds).map { output ->
            if (output == null) DID_NOT_END else if ("works\n" in output) "works" else output.takeLast(3_000)
        }
        return free.zip(ends).toMap()
    }

    @Test
    fun `a full heap at the first use of Log leaves it usable`() {
        // Less than the loading asks for, and what broke a class when it asked for less.
        val free = listOf(256, 512, 1024, 4_608, 5_120, 6_144)

        assertEquals(free.associateWith { "works" }, endsOf("unmade", free))
    }

    @Test
    fun `a full heap at the first entry and flush leaves Log usable`() {
        // Around what the two take to load, so one class or another would break if the making of Log had not loaded it.
        val free = listOf(64, 128, 256, 512, 768, 1024)

        assertEquals(free.associateWith { "works" }, endsOf("made", free))
    }
}
