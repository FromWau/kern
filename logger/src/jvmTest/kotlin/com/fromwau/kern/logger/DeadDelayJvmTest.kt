package com.fromwau.kern.logger

import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertSuccess
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.system.exitProcess
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking

/**
 * A program in which no delay and no timeout of a coroutine ends any more, as after a full heap ended the one thread
 * of the coroutine library that ends them. It waits for a sink whose write hangs.
 */
internal object DeadDelayProgram {
    private fun endEveryDelay() {
        val dead = thread {}
        dead.join()
        val executor = Class.forName("kotlinx.coroutines.DefaultExecutor")
        val field = executor.getDeclaredField("_thread")
        field.isAccessible = true
        field.set(null, dead)
    }

    @JvmStatic
    fun main(args: Array<String>) {
        val hanging = SuspendingSink("hanging") { _, _ ->
            CompletableDeferred<Unit>().await()
            Ok(Unit)
        }
        Log.configure { LoggerConfig(listOf(ConfiguredSink(hanging))) }.assertSuccess()
        endEveryDelay()
        val waiter = thread(isDaemon = true) { runBlocking(sinkDispatcher()) { delay(1.milliseconds) } }
        waiter.join(500)
        check(waiter.isAlive) { "delays still end" }
        Log.tag("app").i { "queued" }

        val timeout = 100.milliseconds
        val result: Any = when (args.single()) {
            "flush" -> Log.flush(timeout)
            "awaitFlushed" -> runBlocking { Log.awaitFlushed(timeout) }
            "close" -> Log.close(timeout)
            else -> runBlocking { Log.awaitClosed(timeout) }
        }
        println(if ("$result".contains(Regex("""TimedOut\(\w+=1\)"""))) "in time" else "$result")
        exitProcess(0)
    }
}

class DeadDelayJvmTest {
    @Test
    fun `every flush and close returns by its timeout though no delay ends`() {
        val calls = listOf("flush", "awaitFlushed", "close", "awaitClosed")
        val children = calls.associateWith { call ->
            val output = File.createTempFile("kern-logger", ".txt")
            val child = ProcessBuilder(
                File(System.getProperty("java.home"), "bin/java").path,
                "-cp",
                System.getProperty("java.class.path"),
                DeadDelayProgram::class.java.name,
                call,
            ).redirectErrorStream(true).redirectOutput(output).start()
            child to output
        }
        try {
            val ends = children.mapValues { entry ->
                (val child = first, val output = second) = entry.value
                if (child.waitFor(15, TimeUnit.SECONDS)) output.readLines().lastOrNull() else "did not end"
            }
            assertEquals(calls.associateWith { "in time" }, ends)
        } finally {
            children.values.forEach { (val child = first, val output = second) ->
                val _ = child.destroyForcibly()
                val _ = output.delete()
            }
        }
    }
}
