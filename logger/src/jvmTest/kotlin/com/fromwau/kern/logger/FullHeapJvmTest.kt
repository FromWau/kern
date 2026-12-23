package com.fromwau.kern.logger

import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.test.support.javaCommand
import java.io.File
import java.util.Random
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.system.exitProcess
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** A program that logs from three threads on a full heap, lets go of the heap, and says whether its sink still writes. */
internal object FullHeapProgram {
    private const val MILLIS = 3_000L

    @Volatile
    private var isWritten = false

    private fun take(entry: LogEntry): EmptyResult<SinkError> {
        if (entry.message == "after") isWritten = true
        return Ok(Unit)
    }

    private val sinks = mapOf(
        "plain" to LogSink("plain", onFailure = SinkFailure.Drop(backoff = Duration.ZERO)) { entry, _ -> take(entry) },
        "suspending" to SuspendingSink("suspending", onFailure = SinkFailure.Drop(backoff = Duration.ZERO)) { entries, _ ->
            entries.forEach { val _ = take(it) }
            Ok(Unit)
        },
    )

    /** Fills the heap to the last bytes and frees a little, a different amount each time, so [log] fails anywhere. */
    private fun fill(until: Long, log: () -> Unit) {
        val held = arrayOfNulls<ByteArray>(60_000)
        val random = Random()
        var size = 0
        while (System.nanoTime() < until) {
            for (bytes in intArrayOf(65_536, 4_096, 256)) {
                try {
                    while (size < held.size) {
                        held[size] = ByteArray(bytes)
                        size++
                    }
                } catch (_: OutOfMemoryError) {
                }
            }
            repeat(20) {
                repeat(random.nextInt(12)) { if (size > 0) held[--size] = null }
                try {
                    log()
                } catch (_: OutOfMemoryError) {
                    // From the arguments of the call, which the logger cannot catch.
                }
            }
        }
    }

    @JvmStatic
    fun main(args: Array<String>) {
        Log.configure { LoggerConfig(listOf(ConfiguredSink(sinks.getValue(args.single())))) }.assertSuccess()
        val log = Log.tag("app")
        log.i { "before" }
        val _ = Log.flush(5.seconds)

        val until = System.nanoTime() + MILLIS * 1_000_000
        List(3) {
            thread {
                try {
                    fill(until) { log.i("a" to 1) { "full" } }
                } catch (_: OutOfMemoryError) {
                }
            }
        }.forEach { it.join() }
        System.gc()

        log.i { "after" }
        val flushed = Log.flush(5.seconds)
        println(if (isWritten) "fine" else "silent: $flushed")
        exitProcess(0)
    }
}

class FullHeapJvmTest {
    @Test
    fun `a flush after a full heap brings every sink back`() {
        val children = List(PROCESSES) { number ->
            val output = File.createTempFile("kern-logger", ".txt")
            val kind = if (number % 2 == 0) "plain" else "suspending"
            val child = ProcessBuilder(javaCommand(FullHeapProgram::class, kind, jvmArgs = listOf("-Xmx64m")))
                .redirectErrorStream(true)
                .redirectOutput(output)
                .start()
            child to output
        }
        try {
            val ends = children.map { (val child = first, val output = second) ->
                if (!child.waitFor(60, TimeUnit.SECONDS)) return@map "the program did not end"
                // The JDK may add lines of its own, about its classes that failed on the full heap.
                output.readText().let { text -> if ("fine\n" in text) "fine" else text.takeLast(SHOWN) }
            }
            assertEquals(List(PROCESSES) { "fine" }, ends)
        } finally {
            children.forEach { (val child = first, val output = second) ->
                val _ = child.destroyForcibly()
                val _ = output.delete()
            }
        }
    }

    private companion object {
        const val PROCESSES = 6
        const val SHOWN = 3_000
    }
}
