package com.fromwau.kern.logger

import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.test.support.javaCommand
import com.fromwau.kern.test.support.runToEnd
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.Volatile
import kotlin.system.exitProcess
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.awaitCancellation

/**
 * Has sinks write, warn, retry, close, hang and be removed until they are let go of. Prints when they are configured,
 * and at the end what became of them.
 */
internal object LateClassesProgram {
    const val CONFIGURED = "== configured =="

    private val isReleased = CountDownLatch(1)

    @Volatile
    private var hasFailed = false

    @Volatile
    private var hasRetried = false

    private val failing = LogSink("failing", onFailure = SinkFailure.Drop(Duration.ZERO)) { entry, _ ->
        check(entry.message != "lost")
        if (entry.message == "hang") isReleased.await()
        Ok(Unit)
    }

    private val retrying = LogSink("retrying", onFailure = SinkFailure.Retry(20.milliseconds)) { _, _ ->
        if (!hasFailed) {
            hasFailed = true
            error("fails once")
        }
        hasRetried = true
        Ok(Unit)
    }

    private val sending = SuspendingSink("sending", gather = Duration.ZERO, timeout = 300.milliseconds) { entries, _ ->
        if (entries.last().message == "hang") awaitCancellation()
        Ok(Unit)
    }

    // Without coroutines, whose classes would otherwise load for this rather than for the logger.
    private fun waitUntil(condition: () -> Boolean) {
        val end = System.nanoTime() + 10_000_000_000
        while (!condition() && System.nanoTime() < end) Thread.sleep(5)
    }

    @JvmStatic
    fun main(args: Array<String>) {
        val logger = Logger()
        val replaced = logger.sinks.value.single()
        logger.configureOn(SinkTerms(retireTimeout = 200.milliseconds)) {
            LoggerConfig(listOf(failing, retrying, sending).map { ConfiguredSink(it) }, onReport = {})
        }.assertSuccess()
        val installed = logger.sinks.value
        waitUntil { replaced.isDone }
        println(CONFIGURED)

        val log = logger.tag("app")
        log.i { "lost" }
        waitUntil { hasRetried }
        val _ = logger.flush(5.seconds)
        log.i { "after" }
        val _ = logger.flush(5.seconds)
        val _ = logger.close(5.seconds)
        log.i { "hang" }
        val _ = logger.flush(50.milliseconds)
        // With the reports on standard error from here on.
        val _ = logger.configure { LoggerConfig(emptyList()) }
        waitUntil { installed.all { it.isDone } }
        isReleased.countDown()
        println("$hasRetried ${installed.first().state.value}")
        exitProcess(0)
    }
}

/**
 * The classes of the logger and of Kotlin whose initializers run only after a sink was configured. Where one first runs
 * on a full heap, its class is broken for good. Those of the JDK and of the coroutine library are not looked at.
 */
class LateClassesJvmTest {
    /** Those that the logger has a catch and something else for. */
    private val replaceable = setOf(
        // The time of an entry, and its text in a warning.
        "kotlin/time/Clock\$System",
        "kotlin/time/InstantJvmKt",
        "kotlin/time/InstantKt",
        "kotlin/time/UnboundLocalDateTime",
        // The spread of a retry, and the clock too.
        "kotlin/random/Random",
        "kotlin/random/PlatformRandomKt",
        "kotlin/internal/PlatformImplementationsKt",
        "kotlin/internal/jdk8/JDK8PlatformImplementations\$ReflectSdkVersion",
        // The text of a report.
        "com/fromwau/kern/logger/FailureLinesKt\$failureLines\$1",
        // The writing of it to standard error, without which it is lost. A terminal made ahead would keep the System.in
        // of that moment from an app that replaces it later.
        "com/fromwau/kern/terminal/PlatformKt",
        "com/fromwau/kern/terminal/Platform_jvmAndroidKt",
        "com/fromwau/kern/terminal/StandardInput\$input\$1",
        "kotlin/text/Charsets",
    )

    private val initializing = Regex("Initializing '((?:kotlin|com/fromwau/kern)/[^']*)'(?! ?\\(no method\\))")

    @Test
    fun `no class that nothing can stand in for waits for its first use after a sink is configured`() {
        val run = runToEnd(javaCommand(LateClassesProgram::class, jvmArgs = listOf("-Xlog:class+init=info")))

        // Not by whole lines, as the JVM may log in the middle of one.
        assertContains(run.output, "true ${SinkState.Done.Abandoned}")
        val late = initializing.findAll(run.output.substringAfter(LateClassesProgram.CONFIGURED))
            .map { it.groupValues[1] }
            .filterNot { it.startsWith(LateClassesProgram::class.java.name.replace('.', '/')) }
            .toSet()
        assertEquals(emptySet(), late - replaceable)
    }
}
