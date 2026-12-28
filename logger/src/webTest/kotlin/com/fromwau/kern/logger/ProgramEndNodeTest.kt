package com.fromwau.kern.logger

import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * How long a Node.js program that never closes its logger goes on after its main, each in a process of its own. A
 * test's `program` is that main: its runner ends the process no sooner than Node.js does by itself.
 */
class ProgramEndNodeTest {
    private val retry = SinkFailure.Retry(100.milliseconds)

    /** What [program] printed of its writes, once its process has ended by itself. */
    private fun printedBy(name: String, program: () -> Unit): List<String>? {
        if (childOf.isNotEmpty()) {
            if (childOf == name) program()
            return null
        }
        val child = runInChild(name, "ProgramEndNodeTest")
        assertFalse(child.hasFailed, child.output)
        return child.output.lines().map { it.trim() }.filter { it.startsWith("write ") }
    }

    private fun logTo(sink: LogSink, vararg messages: String) {
        val logger = testLogger()
        val _ = logger.addOrFail(sink)
        messages.forEach { message -> logger.tag("app").i { message } }
    }

    @Test
    fun `a program with a plain sink that always fails ends`() {
        val printed = printedBy("plain") {
            val sink = LogSink("dead", onFailure = retry) { entry, _ ->
                println("write ${entry.message}")
                Err(refused)
            }
            logTo(sink, "one")
        } ?: return
        assertEquals(listOf("write one"), printed)
    }

    @Test
    fun `a program with a suspending sink that always fails ends`() {
        val printed = printedBy("suspending") {
            val sink = SuspendingSink("dead", retry, gather = 50.milliseconds) { entries, _ ->
                println("write ${entries.joinToString { it.message }}")
                delay(50.milliseconds)
                Err(refused)
            }
            logTo(sink, "one")
        } ?: return
        assertEquals(listOf("write one"), printed)
    }

    @Test
    fun `a program ends only after what gathers and a send that runs`() {
        val printed = printedBy("gathering") {
            val sink = SuspendingSink("slow", retry, batch = 2, gather = 50.milliseconds) { entries, _ ->
                delay(100.milliseconds)
                println("write ${entries.joinToString { it.message }}")
                Ok(Unit)
            }
            logTo(sink, "one", "two", "three")
        } ?: return
        assertEquals(listOf("write one, two", "write three"), printed)
    }

    @Test
    fun `a program ends once a close gave up on a sink that always fails`() {
        val printed = printedBy("given up") {
            val sink = SuspendingSink("dead", retry, gather = 50.milliseconds) { _, _ -> Err(refused) }
            val logger = testLogger()
            val _ = logger.addOrFail(sink)
            logger.tag("app").i { "one" }
            println("write ${logger.close(200.milliseconds)}")
        } ?: return
        assertEquals(1, printed.size, "$printed")
        assertTrue("TimedOut(pending=1" in printed.single(), printed.single())
    }

    @OptIn(DelicateCoroutinesApi::class)
    @Test
    fun `a sink is tried again while a timer of the program runs`() {
        val printed = printedBy("busy") {
            var attempts = 0
            var written = 0
            val sink = LogSink("back", onFailure = retry) { entry, _ ->
                if (++attempts < 3) return@LogSink Err(refused)
                println("write ${entry.message}")
                written++
                Ok(Unit)
            }
            logTo(sink, "one", "two")
            val _ = GlobalScope.launch { while (written < 2) delay(20.milliseconds) }
        } ?: return
        assertEquals(listOf("write one", "write two"), printed)
    }

    @Test
    fun `a program whose main closes the logger tries again until the close is over`() {
        val printed = printedBy("closing") {
            var attempts = 0
            val sink = SuspendingSink("back", retry, gather = 50.milliseconds) { entries, _ ->
                if (++attempts < 3) return@SuspendingSink Err(refused)
                println("write ${entries.joinToString { it.message }}")
                Ok(Unit)
            }
            val logger = testLogger()
            val _ = logger.addOrFail(sink)
            logger.tag("app").i { "one" }
            val _ = logger.close()
        } ?: return
        assertEquals(listOf("write one"), printed)
    }
}
