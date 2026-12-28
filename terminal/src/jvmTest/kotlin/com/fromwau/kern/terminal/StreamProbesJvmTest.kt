package com.fromwau.kern.terminal

import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.hostOs
import com.fromwau.kern.test.support.javaCommand
import com.fromwau.kern.test.support.runToEnd
import com.fromwau.kern.test.support.shellQuoted
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/**
 * The program [StreamProbesJvmTest] starts: writes to the file in its argument which streams are terminals, and after a
 * `;` which are by the C library alone, where it may be called.
 */
object StreamProbesChild {
    @JvmStatic
    fun main(args: Array<String>) {
        val terminal = defaultTerminal()
        val seen = listOfNotNull(
            "in".takeIf { terminal.inIsTerminal },
            "out".takeIf { terminal.outIsTerminal },
            "err".takeIf { terminal.errIsTerminal },
            "ansi".takeIf { terminal.ansi },
            "errAnsi".takeIf { terminal.errAnsi },
        )
        val asked = listOf("in", "out", "err").filterIndexed { descriptor, _ -> isatty(descriptor) == true }
        File(args.single()).writeText("${seen.joinToString(" ")};${asked.joinToString(" ")}")
    }
}

/** Which streams a JVM in a real pseudo-terminal takes for one, as `script` starts it. */
class StreamProbesJvmTest {
    /** What the child saw with [redirection] after its command, and what the terminal showed. */
    private fun seenWith(redirection: String, jvmArgs: List<String>): Pair<String, String> {
        val answer = File.createTempFile("kern-streams", ".txt")
        try {
            val child = javaCommand(StreamProbesChild::class, answer.path, jvmArgs = jvmArgs)
                .joinToString(" ") { it.shellQuoted() }
            val command = "$child $redirection"
            val script = if (hostOs == HostOs.Linux) {
                listOf("script", "-qec", command, "/dev/null")
            } else {
                listOf("script", "-q", "/dev/null", "/bin/sh", "-c", command)
            }
            val variables = listOf("NO_COLOR", "FORCE_COLOR", "CLICOLOR", "CLICOLOR_FORCE").associateWith { null }
            val ended = runToEnd(script, environment = variables + ("TERM" to "xterm"))
            assertEquals(0, ended.code, ended.output)
            return Pair(answer.readText(), ended.output)
        } finally {
            val _ = answer.delete()
        }
    }

    private fun assertEachStreamAsked(
        jvmArgs: List<String> = emptyList(),
        callsIsatty: Boolean = false,
    ) {
        val expected = mapOf(
            "" to "in out err ansi errAnsi",
            "2>/dev/null" to "in out ansi",
            ">/dev/null" to "in err errAnsi",
            "| cat" to "in err errAnsi",
            "</dev/null" to "out err ansi errAnsi",
            "</dev/null >/dev/null 2>&1" to "",
        )
        for ((val redirection = key, val streams = value) in expected) {
            (val seen = first, val shown = second) = seenWith(redirection, jvmArgs)
            val asked = if (callsIsatty) streams.split(" ").filter { it in listOf("in", "out", "err") } else emptyList()
            assertEquals("$streams;${asked.joinToString(" ")}", seen, "with: $redirection")
            assertFalse("WARNING" in shown, shown)
        }
    }

    @Test
    fun `on Linux each stream is asked on its own`() {
        if (hostOs != HostOs.Linux) return println("skipped: only Linux says where a stream goes")
        assertEachStreamAsked()
    }

    @Test
    fun `with native access each stream is asked on its own on macOS too`() {
        if (hostOs == HostOs.Windows) return println("skipped: Windows has no script")
        if (Runtime.version().feature() < 22) return println("skipped: the JDK cannot call isatty before 22")
        assertEachStreamAsked(jvmArgs = listOf("--enable-native-access=ALL-UNNAMED"), callsIsatty = true)
    }

    @Test
    fun `isatty says what the terminal is and is not asked without native access`() {
        // The tests run with their streams on pipes and files. Windows is never asked.
        val allowed = hostOs != HostOs.Windows && StreamProbesJvmTest::class.java.module.mayCallNative()
        assertEquals(if (allowed) false else null, isatty(descriptor = 1))
    }
}
