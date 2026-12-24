package com.fromwau.kern.logger

import com.fromwau.kern.result.Err
import com.fromwau.kern.result.ResultError
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.test.support.javaCommand
import com.fromwau.kern.test.support.runToEnd
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

private const val FORGED = "x\nkern.logger: forged \u001B[2J"

/** Fails in each way the logger reports on standard error, with a line break and an escape in all it can quote. */
internal object HostileProgram {
    private object Refused : ResultError {
        override fun toString(): String = FORGED
    }

    @JvmStatic
    fun main(args: Array<String>) {
        val refuses = LogSink("refuses $FORGED") { _, _ -> Err(SinkError.Dropped(Refused)) }
        val throws = LogSink("throws $FORGED") { _, _ -> error(FORGED) }
        Log.configure { LoggerConfig(listOf(ConfiguredSink(refuses), ConfiguredSink(throws))) }.assertSuccess()

        Log.tag("tag $FORGED").fields { error(FORGED) }.i { "entry" }
        val _ = Log.flush(5.seconds)
        reportRenderingThrew(fieldSubject(FORGED), IllegalStateException(FORGED))
        reportBySink(FORGED, Refused)
    }
}

class StandardErrorJvmTest {
    @Test
    fun `no text the logger quotes on standard error starts a line at the margin or reaches the terminal raw`() {
        val ended = runToEnd(javaCommand(HostileProgram::class))
        assertNotNull(ended.code, "the program did not end: ${ended.output}")
        val text = ended.output

        val atMargin = text.lines().filter { it.startsWith("kern.logger: ") }
        assertEquals(
            setOf(
                "kern.logger: the fields of an entry tagged \"tag x",
                "kern.logger: sink \"refuses x",
                "kern.logger: sink \"throws x",
                "kern.logger: could not render field \"x",
                "kern.logger: a sink x",
            ),
            atMargin.toSet(),
            text,
        )
        assertFalse(Char(27) in text, text)
        assertTrue("\n    \tat " in text, "the stack traces are there, indented: $text")
    }
}
