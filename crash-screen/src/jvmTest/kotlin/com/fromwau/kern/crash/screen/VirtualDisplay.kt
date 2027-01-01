package com.fromwau.kern.crash.screen

import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.hostOs
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

private val START_LIMIT = 20.seconds

/**
 * Runs [block] with the environment that puts a child's windows on a display of its own, never on the one of whoever
 * runs the tests: an Xvfb on Linux. Skips the test where there is none. macOS and Windows have just the one display.
 */
internal fun <T> withDisplay(block: (Map<String, String?>) -> T): T {
    if (hostOs != HostOs.Linux) return block(emptyMap())
    val isInstalled = System.getenv("PATH").orEmpty().split(':').any { File(it, "Xvfb").canExecute() }
    assumeTrue(isInstalled, "no Xvfb to show a window on")

    val output = File.createTempFile("kern-xvfb", ".txt")
    // -terminate ends it with its last client, should these tests be killed before they can end it.
    val xvfb = ProcessBuilder(
        "Xvfb", "-displayfd", "1", "-screen", "0", "1280x800x24", "-nolisten", "tcp", "-terminate",
    ).redirectOutput(output).redirectError(ProcessBuilder.Redirect.DISCARD).start()
    try {
        val deadline = TimeSource.Monotonic.markNow() + START_LIMIT
        while (!output.readText().endsWith('\n')) {
            check(xvfb.isAlive && deadline.hasNotPassedNow()) { "Xvfb did not start" }
            Thread.sleep(20)
        }
        val display = output.readText().trim()
        return block(mapOf("DISPLAY" to ":$display", "WAYLAND_DISPLAY" to null, "XAUTHORITY" to null))
    } finally {
        val _ = xvfb.destroy()
        if (!xvfb.waitFor(5, TimeUnit.SECONDS)) {
            val _ = xvfb.destroyForcibly()
        }
        val _ = output.delete()
    }
}
