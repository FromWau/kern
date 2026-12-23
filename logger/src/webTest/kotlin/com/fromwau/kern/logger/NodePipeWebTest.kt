package com.fromwau.kern.logger

import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.hostOs
import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.runTest

/** What a wait for the console of a real Node.js program says, by what reads the pipe behind it. */
class NodePipeWebTest {
    // Far more than a pipe holds, and fewer than a sink's queue drops.
    private val lines = List(5_000) { "line $it ${"x".repeat(200)}" }

    private fun piped(
        name: String,
        reader: PipeReader,
        program: suspend (Logger) -> Unit,
        check: (PipedResult) -> Unit,
    ): TestResult = runTest {
        when (childOf) {
            "" -> check(runPiped(name, "NodePipeWebTest", reader))
            name -> {
                reportToParent("begins")
                val logger = Logger()
                lines.forEach { line -> logger.tag("app").i { line } }
                program(logger)
            }
        }
    }

    private fun PipedResult.assertHasEveryLine() {
        val received = output.filter { " app - line " in it }.map { it.substringAfter(" app - ") }
        assertEquals(lines.size, received.size, "$reports $errors")
        assertEquals(lines, received)
    }

    private fun PipedResult.assertEndedWith(vararg reports: String) {
        assertEquals(listOf("begins", *reports), this.reports, errors)
        assertEquals(0, exitCode, errors)
    }

    /** What [result] says of the one sink, with whether its count is one that some of [lines] can have. */
    private fun told(result: EmptyResult<CloseError>): String = when (result) {
        is Ok -> "Ok"
        is Err -> result.error.errors.getValue("platform").joinToString {
            when (it) {
                is SinkError.TimedOut -> "TimedOut ${it.pending in 1..lines.size}"
                is SinkError.Lost -> "Lost ${it.count in 1..lines.size}"
                else -> "$it"
            }
        }
    }

    @Test
    fun `an exit after awaitClosed loses no line to a reader that starts late`() = piped(
        "closed",
        PipeReader.LATE,
        program = { logger ->
            reportToParent(told(logger.awaitClosed(15.seconds)))
            exitNode(0)
        },
        check = {
            it.assertHasEveryLine()
            it.assertEndedWith("Ok")
        },
    )

    @Test
    fun `an exit after awaitFlushed loses no line to a reader that starts late`() = piped(
        "flushed",
        PipeReader.LATE,
        program = { logger ->
            reportToParent("${logger.awaitFlushed(15.seconds) == Ok(Flushed.FullyWritten)}")
            exitNode(0)
        },
        check = {
            it.assertHasEveryLine()
            it.assertEndedWith("true")
        },
    )

    @Test
    fun `awaitFlushed and awaitClosed end at their limit when nobody reads the pipe`() = piped(
        "stuck",
        PipeReader.NONE,
        program = { logger ->
            val start = TimeSource.Monotonic.markNow()
            val flushed = logger.awaitFlushed(200.milliseconds)
            val pending = ((flushed as? Ok)?.value as? Flushed.StillQueued)?.pending?.get("platform")
            reportToParent("${pending is Pending.TimedOut && pending.count in 1..lines.size}")
            reportToParent(told(logger.awaitClosed(200.milliseconds)))
            reportToParent("${start.elapsedNow() >= 400.milliseconds}")
            exitNode(0)
        },
        check = {
            // Node.js writes to a pipe on Windows before the log line returns, so there the program never gets to a
            // wait of kern's.
            if (hostOs != HostOs.Windows) it.assertEndedWith("true", "TimedOut true", "true")
        },
    )

    @Test
    fun `lines that a closed pipe did not take count as lost`() = piped(
        "gone",
        PipeReader.GONE,
        program = { logger ->
            reportToParent(told(logger.awaitClosed(15.seconds)))
            reportToParent("${logger.sinks.value.single().health.value.lastError}")
            exitNode(0)
        },
        check = { it.assertEndedWith("Lost true", "Dropped(error=BrokenPipe(stream=Out))") },
    )

    @OptIn(DelicateCoroutinesApi::class)
    @Test
    fun `a wait that Node never answers keeps no program running`() = piped(
        "unanswered",
        PipeReader.LATE,
        program = { logger ->
            neverAnswerWrites()
            logger.tag("app").i { "one more" }
            val _ = GlobalScope.launch { val _ = logger.awaitClosed(10.minutes) }
        },
        check = { it.assertEndedWith() },
    )
}
