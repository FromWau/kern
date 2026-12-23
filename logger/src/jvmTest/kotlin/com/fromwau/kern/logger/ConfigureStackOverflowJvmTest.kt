package com.fromwau.kern.logger

import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.test.support.javaCommand
import com.fromwau.kern.test.support.runToEnd
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.system.exitProcess
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/**
 * A program that swaps the sink of a logger from a stack with a few levels more left each time, and says where that
 * left a sink open or silent, or threw with the new config in force.
 */
internal object ConfigureOnFullStackProgram {
    private const val HEIGHTS = 600
    private const val LEVELS = 2

    private class Kept(override val name: String) : LogSink {
        val written = CopyOnWriteArrayList<String>()

        override fun write(
            entry: LogEntry,
            config: SinkConfig,
        ): EmptyResult<SinkError> {
            written += entry.message
            return Ok(Unit)
        }
    }

    /** Overflows the stack, then runs [block] once [height] calls have returned. Returns how many have. */
    private fun atHeight(height: Int, block: () -> Unit): Int {
        val returned = try {
            atHeight(height, block)
        } catch (_: StackOverflowError) {
            0
        }
        if (returned == height) block()
        return returned + 1
    }

    private var refused = 0

    /** What went wrong at [height], or null. */
    private fun swapAt(height: Int): String? {
        val logger = Logger()
        val old = Kept("old")
        val new = Kept("new")
        logger.configure { LoggerConfig(listOf(ConfiguredSink(old))) }.assertSuccess()
        logger.tag("app").i { "before" }
        val _ = logger.flush()
        val handle = logger.sinks.value.single()
        val next = LoggerConfig(listOf(ConfiguredSink(new)))
        var thrown: Throwable? = null
        val deep = Thread(
            null,
            {
                val _ = atHeight(height) {
                    try {
                        val _ = logger.configure { next }
                    } catch (e: Throwable) {
                        thrown = e
                    }
                }
            },
            "deep",
            512 * 1024L,
        )
        deep.start()
        deep.join()
        if (thrown != null) refused++
        val inForce = if (thrown == null) new else old
        val configured = logger.config.value.sinks.map { it.sink }
        if (configured != listOf(inForce)) return "$configured are configured after $thrown"
        logger.tag("app").i { "after" }
        val _ = logger.flush(1.seconds)
        if (inForce.written.lastOrNull() != "after") return "${inForce.name} is silent after $thrown"
        logger.configure { LoggerConfig(emptyList()) }.assertSuccess()
        val end = runBlocking { withTimeoutOrNull(1.seconds) { handle.state.first { it is SinkState.Done } } }
        return if (end == SinkState.Done.Closed) null else "old is ${handle.state.value} after $thrown"
    }

    @JvmStatic
    fun main(args: Array<String>) {
        val wrong = (0..<HEIGHTS).map { it * LEVELS }.mapNotNull { height -> swapAt(height)?.let { "$height: $it" } }
        // With all or none refused, the heights missed the stretch where one fails halfway.
        println(if (wrong.isEmpty() && refused in 1..<HEIGHTS) "fine" else "$refused refused, wrong: ${wrong.size}")
        println(wrong.take(10).joinToString("\n"))
        exitProcess(0)
    }
}

class ConfigureStackOverflowJvmTest {
    @Test
    fun `a configure on a nearly full stack changes all or nothing`() {
        val output = runToEnd(javaCommand(ConfigureOnFullStackProgram::class)).output

        assertContains(output.lines(), "fine")
    }
}
