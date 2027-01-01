package com.fromwau.kern.crash.screen

import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.hostOs
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

private val START_LIMIT = 20.seconds
private const val TRIES = 5
private const val NO_XVFB = "no Xvfb to show a window on"

/** Far above the numbers real sessions, `xvfb-run` and ssh take, which count up from 0, 99 and 10. */
private val DISPLAY_NUMBERS = 20_000..50_000

/**
 * Runs [block] with the environment that puts a child's windows on a display of its own, never on the one of whoever
 * runs the tests: an Xvfb on Linux. Where there is none the test is skipped, and fails in CI. macOS and Windows have
 * just the one display.
 */
internal fun <T> withDisplay(block: (Map<String, String?>) -> T): T {
    if (hostOs != HostOs.Linux) return block(emptyMap())
    val hasXvfb = isInstalled("Xvfb")
    if (System.getenv("CI") == null) assumeTrue(hasXvfb, NO_XVFB) else check(hasXvfb) { NO_XVFB }

    repeat(TRIES) {
        val number = freeDisplayNumber()
        val output = File.createTempFile("kern-xvfb", ".txt")
        val xvfb = startXvfb(number, output)
        try {
            if (xvfb.hasStarted(output)) {
                return block(mapOf("DISPLAY" to ":$number", "WAYLAND_DISPLAY" to null, "XAUTHORITY" to null))
            }
        } finally {
            // By SIGTERM, on which it removes its own lock and socket.
            xvfb.destroy()
            if (!xvfb.waitFor(5, TimeUnit.SECONDS)) {
                val _ = xvfb.destroyForcibly()
            }
            val _ = output.delete()
        }
    }
    error("Xvfb did not start in $TRIES tries")
}

/** A number without a lock or a socket, so that no other server's is ever touched. */
private fun freeDisplayNumber(): Int = generateSequence { DISPLAY_NUMBERS.random() }
    .first { !File("/tmp/.X$it-lock").exists() && !File("/tmp/.X11-unix/X$it").exists() }

/** Starts an Xvfb for display [number], which writes that number to [output] once it takes clients. */
private fun startXvfb(
    number: Int,
    output: File,
): Process {
    // Ends it with the JVM that started it, should these tests be killed before they can.
    val withParent = if (isInstalled("setpriv")) listOf("setpriv", "--pdeathsig", "TERM") else emptyList()
    // -displayfd only reports here. Without a number before it, it would take the lowest free one, such as :0.
    val xvfb = listOf("Xvfb", ":$number", "-displayfd", "1", "-screen", "0", "1280x800x24", "-nolisten", "tcp")
    return ProcessBuilder(withParent + xvfb)
        .redirectOutput(output)
        .redirectError(ProcessBuilder.Redirect.DISCARD)
        .start()
}

private fun Process.hasStarted(output: File): Boolean {
    val deadline = TimeSource.Monotonic.markNow() + START_LIMIT
    while (isAlive && deadline.hasNotPassedNow()) {
        if (output.readText().endsWith('\n')) return true
        Thread.sleep(20)
    }
    return false
}

private fun isInstalled(program: String): Boolean =
    System.getenv("PATH").orEmpty().split(':').any { File(it, program).canExecute() }
