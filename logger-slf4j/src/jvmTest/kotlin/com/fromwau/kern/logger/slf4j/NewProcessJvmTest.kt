package com.fromwau.kern.logger.slf4j

import com.fromwau.kern.logger.ConfiguredSink
import com.fromwau.kern.logger.Log
import com.fromwau.kern.logger.LoggerConfig
import com.fromwau.kern.logger.test.TestSink
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.test.support.javaCommand
import java.io.File
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.slf4j.MDC
import org.slf4j.helpers.SubstituteLogger

private const val THREADS = 8
private const val PROCESSES = 4
private const val OVERFLOWS = 8

// The default of 5 seconds is too little where several new JVMs share a busy machine.
private val PATIENCE = 40.seconds

/** Uses SLF4J for the first time on several threads at once, with the sinks `Log` starts with. */
internal object FirstUseProgram {
    @JvmStatic
    fun main(args: Array<String>) {
        val start = CyclicBarrier(THREADS)
        val started = CyclicBarrier(THREADS)
        List(THREADS) { id ->
            thread(name = "t$id") {
                val _ = start.await()
                MDC.put("id", "$id")
                val log = LoggerFactory.getLogger("t$id")
                log.info("early")
                val _ = started.await()
                MDC.put("id", "$id")
                if (log.isForgotten()) println("forgotten t$id") else log.info("late")
            }
        }.forEach { it.join() }
        Log.close(PATIENCE).assertSuccess()
    }

    // SLF4J never connects a logger that a thread asks for in the instant its start ends.
    private fun Logger.isForgotten(): Boolean = this is SubstituteLogger && (isDelegateNull || isDelegateNOP)
}

/** Uses its SLF4J logger for the first time when the stack is full, at every level on the way out. */
internal object OverflowProgram {
    private val log = LoggerFactory.getLogger("app")

    private fun recurse(depth: Int): Int = try {
        recurse(depth + 1) + 1
    } catch (e: StackOverflowError) {
        log.atError().setCause(e).addKeyValue("depth", depth).log("overflowed at {}", depth)
        log.error("overflowed at {}", depth, e)
        throw e
    }

    @JvmStatic
    fun main(args: Array<String>) {
        val sink = TestSink()
        Log.configure { LoggerConfig(listOf(ConfiguredSink(sink))) }.assertSuccess()
        // The logger has to load its own classes before the stack is full.
        repeat(3) { Log.tag("app").i("call" to it) { "call $it" } }
        repeat(OVERFLOWS) { round ->
            val deep = Thread(null, { val _ = runCatching { recurse(0) } }, "deep", 250_000)
            deep.start()
            deep.join()
            log.error("after {}", round)
            log.atError().addKeyValue("round", round).log("fluent after {}", round)
            val _ = Log.flush(PATIENCE)
            val last = sink.received.takeLast(2).map { it.message }
            check(last == listOf("after $round", "fluent after $round")) { "after overflow $round: $last" }
        }
        println("fine")
    }
}

class NewProcessJvmTest {
    /** The lines each of several runs of [program] prints to standard output, and its exit code where that is not 0. */
    private fun linesOf(program: KClass<*>): List<List<String>> {
        val children = List(PROCESSES) {
            val output = File.createTempFile("kern-slf4j", ".txt")
            val child = ProcessBuilder(javaCommand(program, jvmArgs = listOf("-Xmx256m")))
                .redirectError(ProcessBuilder.Redirect.DISCARD)
                .redirectOutput(output)
                .start()
            child to output
        }
        try {
            return children.map { (val child = first, val output = second) ->
                when {
                    !child.waitFor(60, TimeUnit.SECONDS) -> listOf("the program did not end")
                    child.exitValue() != 0 -> output.readLines() + "exit code ${child.exitValue()}"
                    else -> output.readLines()
                }
            }
        } finally {
            children.forEach { (val child = first, val output = second) ->
                val _ = child.destroyForcibly()
                val _ = output.delete()
            }
        }
    }

    @Test
    fun `a first use on several threads at once prints their lines with only their own values and threads`() {
        val line = Regex("""INFO +t(\d) - (early|late)(?: id=(\d))? thread=t(\d)$""")
        linesOf(FirstUseProgram::class).forEach { lines ->
            val printed = lines.mapNotNull { line.find(it)?.groupValues }
            val forgotten = lines.filter { it.startsWith("forgotten t") }.map { it.removePrefix("forgotten t") }

            val late = printed.filter { it[2] == "late" }
            assertEquals(List(THREADS) { "$it" }, (late.map { it[1] } + forgotten).sorted(), lines.joinToString("\n"))
            assertEquals(late.map { it[1] }, late.map { it[3] })
            val early = printed.filter { it[2] == "early" }
            assertEquals(early.distinctBy { it[1] }, early)
            assertEquals(printed.map { it[1] }, printed.map { it[4] })
            assertEquals(emptyList(), early.filter { it[3].isNotEmpty() && it[3] != it[1] })
        }
    }

    @Test
    fun `logging still works after a first use on a full stack`() {
        assertEquals(List(PROCESSES) { listOf("fine") }, linesOf(OverflowProgram::class))
    }
}
