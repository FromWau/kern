package com.fromwau.kern.process

import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.hostOs
import com.fromwau.kern.test.support.javaCommand
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

class ShutdownJvmTest {
    @Test
    fun `SIGINT runs the handler once on a thread of its own, then exits 130`() {
        val child = Child.start("handle")
        child.signal("INT")

        val exit = child.finish()
        assertEquals(130, exit.code, exit.toString())
        val handled = exit.lines.filter { it.startsWith("handled") }
        assertEquals(1, handled.size, exit.toString())
        val thread = handled.single().substringAfter(" on ")
        assertTrue(handled.single().startsWith("handled Interrupt "), exit.toString())
        assertTrue(thread != "main" && thread != "Signal Dispatcher" && !thread.startsWith("SIG"), thread)
    }

    @Test
    fun `SIGTERM exits 143`() {
        val child = Child.start("handle")
        child.signal("TERM")

        val exit = child.finish()
        assertEquals(143, exit.code, exit.toString())
        assertTrue("handled Terminate" in exit.lines.single { it.startsWith("handled") }, exit.toString())
    }

    @Test
    fun `SIGHUP exits 129`() {
        if (hostOs == HostOs.Windows) return println(NO_SIGHUP)
        val child = Child.start("handle")
        child.signal("HUP")

        val exit = child.finish()
        assertEquals(129, exit.code, exit.toString())
        assertTrue("handled Hangup" in exit.lines.single { it.startsWith("handled") }, exit.toString())
    }

    @Test
    fun `a second request while the handler runs exits at once with its own code`() {
        val child = Child.start("block")
        child.signal("TERM")
        child.awaitLine("handling Terminate")
        child.signal(secondRequest.signal)

        val exit = child.finish()
        assertTrue("rest of the handler" !in exit.lines, exit.toString())
        assertEquals(secondRequest.code, exit.code, exit.toString())
    }

    @Test
    fun `a handler that throws prints its stack trace and still exits 143`() {
        val child = Child.start("throw")
        child.signal("TERM")

        val exit = child.finish()
        assertEquals(143, exit.code, exit.toString())
        assertTrue("java.lang.IllegalStateException: the handler failed" in exit.stderr, exit.toString())
        assertTrue("\tat com.fromwau.kern.process.ShutdownChild" in exit.stderr, exit.toString())
    }

    @Test
    fun `a handler's throw reaches the default uncaught exception handler and still exits 143`() {
        val child = Child.start("throw, default handler")
        child.signal("TERM")

        val exit = child.finish()
        assertEquals(143, exit.code, exit.toString())
        assertTrue("kern shutdown handler reported the handler failed" in exit.lines, exit.toString())
    }

    @Test
    fun `a handler that throws exits with the request's code even with an exitCode given at install`() {
        val child = Child.start("throw exit 0")
        child.signal("TERM")

        val exit = child.finish()
        assertEquals(143, exit.code, exit.toString())
    }

    @Test
    fun `main exiting the moment the handler returns still exits with the handler's code`() {
        val child = Child.start("main exits as the handler returns")
        child.signal("TERM")

        val exit = child.finish()
        assertEquals(0, exit.code, exit.toString())
    }

    @Test
    fun `a hangup ignored at start stays ignored while a terminate is handled`() {
        if (hostOs == HostOs.Windows) return println(NO_SIGHUP)
        val child = Child.start("handle", ignoredAtStart = "HUP")
        child.signal("HUP")
        child.signal("TERM")

        val exit = child.finish()
        assertEquals(143, exit.code, exit.toString())
        assertEquals(
            listOf("handled Terminate"),
            exit.lines.filter { it.startsWith("handled") }.map { it.substringBefore(" on ") },
            exit.toString(),
        )
    }

    @Test
    fun `an interrupt ignored at start stays ignored while a terminate is handled`() {
        if (hostOs == HostOs.Windows) return println(NO_IGNORED_CTRL_C)
        val child = Child.start("handle", ignoredAtStart = "INT")
        child.signal("INT")
        child.signal("TERM")

        val exit = child.finish()
        assertEquals(143, exit.code, exit.toString())
        assertEquals(listOf("handled Terminate"), handled(exit), exit.toString())
    }

    @Test
    fun `a terminate ignored at start stays ignored while an interrupt is handled`() {
        if (hostOs == HostOs.Windows) return println(NO_IGNORED_TERMINATE)
        val child = Child.start("handle", ignoredAtStart = "TERM")
        child.signal("TERM")
        child.signal("INT")

        val exit = child.finish()
        assertEquals(130, exit.code, exit.toString())
        assertEquals(listOf("handled Interrupt"), handled(exit), exit.toString())
    }

    @Test
    fun `SIGQUIT is no request and the JVM prints its thread dump and keeps running`() {
        if (hostOs == HostOs.Windows) return println("skipped: Windows has no SIGQUIT")
        val child = Child.start("handle")
        child.signal("QUIT")
        child.awaitLine("a thread dump") { it.startsWith("Full thread dump") }
        child.signal("TERM")

        val exit = child.finish()
        assertEquals(143, exit.code, exit.toString())
        assertEquals(listOf("handled Terminate"), handled(exit), exit.toString())
    }

    @Test
    fun `SIGPIPE is no request and the JVM catches it and keeps running`() {
        if (hostOs == HostOs.Windows) return println("skipped: Windows has no SIGPIPE")
        val child = Child.start("handle")
        child.signal("PIPE")
        child.signal("TERM")

        val exit = child.finish()
        assertEquals(143, exit.code, exit.toString())
        assertEquals(listOf("handled Terminate"), handled(exit), exit.toString())
    }

    @Test
    fun `a stop records an interrupt`() {
        val child = Child.start("stop")
        child.signal("INT")

        val exit = child.finish()
        assertEquals(130, exit.code, exit.toString())
        assertEquals(listOf("job finished after Interrupt"), exit.lines.drop(1), exit.toString())
    }

    @Test
    fun `a stop records a hangup`() {
        if (hostOs == HostOs.Windows) return println(NO_SIGHUP)
        val child = Child.start("stop")
        child.signal("HUP")

        val exit = child.finish()
        assertEquals(129, exit.code, exit.toString())
        assertEquals(listOf("job finished after Hangup"), exit.lines.drop(1), exit.toString())
    }

    @Test
    fun `a stop leaves an interrupt ignored at start ignored`() {
        if (hostOs == HostOs.Windows) return println(NO_IGNORED_CTRL_C)
        val child = Child.start("stop", ignoredAtStart = "INT")
        child.signal("INT")
        child.signal("TERM")

        val exit = child.finish()
        assertEquals(143, exit.code, exit.toString())
        assertEquals(listOf("job finished after Terminate"), exit.lines.drop(1), exit.toString())
    }

    /** A request as it reaches the JVM: by [signal], handled as [request], ending the process with [code]. */
    private data class Delivered(val signal: String, val request: ShutdownRequest, val code: Int)

    // Under -Xrs a Windows JVM reserves INT and TERM; it has no SIGHUP to reserve.
    private val reservedUnderXrs = if (hostOs == HostOs.Windows) {
        "Reserved(requests=[Interrupt, Terminate])"
    } else {
        "Reserved(requests=[Interrupt, Terminate, Hangup])"
    }

    private fun handled(exit: Child.Exit): List<String> =
        exit.lines.filter { it.startsWith("handled") }.map { it.substringBefore(" on ") }

    /** A request that follows a TERM and ends the process with a code of its own; Windows has no SIGHUP. */
    private val secondRequest = if (hostOs == HostOs.Windows) {
        Delivered("INT", ShutdownRequest.Interrupt, 130)
    } else {
        Delivered("HUP", ShutdownRequest.Hangup, 129)
    }

    @Test
    fun `main returning while the handler runs still exits 143 once the handler is done`() {
        val child = Child.start("main returns")
        child.signal("TERM")

        val exit = child.finish()
        assertEquals(143, exit.code, exit.toString())
        assertEquals(listOf("main returned", "handler finished"), exit.lines.drop(1), exit.toString())
    }

    @Test
    fun `the exit after the handler lets a slow app shutdown hook finish`() {
        val child = Child.start("slow app hook")
        child.signal("TERM")

        val exit = child.finish()
        assertEquals(143, exit.code, exit.toString())
        assertEquals(listOf("handled Terminate", "app hook finished"), exit.lines.drop(1), exit.toString())
    }

    @Test
    fun `an exitCode given at install replaces the request's code`() {
        val child = Child.start("handle exit 0")
        child.signal("TERM")

        val exit = child.finish()
        assertEquals(0, exit.code, exit.toString())
        assertTrue("handled Terminate" in exit.lines, exit.toString())
    }

    @Test
    fun `a code the handler returns is the exit code`() {
        val child = Child.start("returns 3")
        child.signal("TERM")

        val exit = child.finish()
        assertEquals(3, exit.code, exit.toString())
    }

    @Test
    fun `a handler that returns minus one exits as exit does with it`() {
        val child = Child.start("returns -1")
        child.signal("TERM")

        val exit = child.finish()
        // Windows keeps all 32 bits of an exit code, the others the lowest eight.
        val expected = if (hostOs == HostOs.Windows) -1 else 255
        assertEquals(expected, exit.code, exit.toString())
    }

    @Test
    fun `a code the handler returns wins over an exit of main that waits for it`() {
        val child = Child.start("returns 5 during main's exit")
        child.signal("TERM")

        val exit = child.finish()
        assertEquals(5, exit.code, exit.toString())
    }

    @Test
    fun `a second request exits with its own code even with an exitCode given at install`() {
        val child = Child.start("block exit 0")
        child.signal("TERM")
        child.awaitLine("handling Terminate")
        child.signal(secondRequest.signal)

        val exit = child.finish()
        assertEquals(secondRequest.code, exit.code, exit.toString())
    }

    @Test
    fun `main exiting with its own code while the handler runs exits with the handler's code once it is done`() {
        val child = Child.start("main exits 3")
        child.signal("TERM")

        val exit = child.finish()
        assertEquals(5, exit.code, exit.toString())
        assertEquals(listOf("main exits 3", "handler finished"), exit.lines.drop(1), exit.toString())
    }

    @Test
    fun `a handler that calls exitProcess while main is exiting leaves main's code`() {
        val child = Child.start("handler exits during main's exit")
        child.signal("TERM")

        val exit = child.finish()
        assertEquals(3, exit.code, exit.toString())
    }

    @Test
    fun `a handler whose exception cannot be printed still ends a waiting exit with the request's code`() {
        val child = Child.start("unprintable during main's exit")
        child.signal("TERM")

        val exit = child.finish()
        assertEquals(143, exit.code, exit.toString())
    }

    @Test
    fun `a handler that calls exitProcess picks the exit code`() {
        val child = Child.start("exit3")
        child.signal("TERM")

        val exit = child.finish()
        assertEquals(3, exit.code, exit.toString())
    }

    @Test
    fun `a stop lets the loop finish its job, then main returning exits 143`() {
        val child = Child.start("stop")
        child.signal("TERM")

        val exit = child.finish()
        assertEquals(143, exit.code, exit.toString())
        assertEquals(listOf("job finished after Terminate"), exit.lines.drop(1), exit.toString())
    }

    @Test
    fun `a stop with an exitCode exits with it`() {
        val child = Child.start("stop exit 0")
        child.signal("TERM")

        val exit = child.finish()
        assertEquals(0, exit.code, exit.toString())
        assertEquals(listOf("job finished after Terminate"), exit.lines.drop(1), exit.toString())
    }

    @Test
    fun `an exitProcess after a stop still exits with the request's code`() {
        val child = Child.start("stop then exit 7")
        child.signal("TERM")

        val exit = child.finish()
        assertEquals(143, exit.code, exit.toString())
    }

    @Test
    fun `main returning after a stop lets a slow app shutdown hook finish`() {
        val child = Child.start("stop, slow app hook")
        child.signal("TERM")

        val exit = child.finish()
        assertEquals(143, exit.code, exit.toString())
        assertEquals(listOf("job finished after Terminate", "app hook finished"), exit.lines.drop(1), exit.toString())
    }

    @Test
    fun `an exitProcess after a stop lets a slow app shutdown hook finish`() {
        val child = Child.start("stop, slow app hook, exit 7")
        child.signal("TERM")

        val exit = child.finish()
        assertEquals(143, exit.code, exit.toString())
        assertEquals(listOf("job finished after Terminate", "app hook finished"), exit.lines.drop(1), exit.toString())
    }

    @Test
    fun `an exitProcess after a stop does not wait for a worker started before the request`() {
        val child = Child.start("stop, endless worker, exit 7")
        child.signal("TERM")

        val exit = child.finish()
        assertEquals(143, exit.code, exit.toString())
    }

    @Test
    fun `a stop request after main returned ends the process although a worker still runs`() {
        val child = Child.start("stop, endless worker, main returned")
        child.awaitLine("main returned")
        child.signal("TERM")

        val exit = child.finish()
        assertEquals(143, exit.code, exit.toString())
    }

    @Test
    fun `a stop request after main returned exits with the exitCode given`() {
        val child = Child.start("stop exit 0, endless worker, main returned")
        child.awaitLine("main returned")
        child.signal("TERM")

        val exit = child.finish()
        assertEquals(0, exit.code, exit.toString())
    }

    @Test
    fun `main returning after a stop request ends the process although a worker still runs`() {
        val child = Child.start("stop, endless worker, main returns after the request")
        child.signal("TERM")

        val exit = child.finish()
        assertEquals(143, exit.code, exit.toString())
        assertEquals(listOf("main returns"), exit.lines.drop(1), exit.toString())
    }

    @Test
    fun `an exitProcess from a thread started after the request, once main returned, still exits 143`() {
        val child = Child.start("stop, late exit 9, main returns")
        child.signal("TERM")

        val exit = child.finish()
        assertEquals(143, exit.code, exit.toString())
    }

    @Test
    fun `an exitProcess from a thread started after the request, while main runs, exits 143`() {
        val child = Child.start("stop, late exit 9, main runs")
        child.signal("TERM")

        val exit = child.finish()
        assertEquals(143, exit.code, exit.toString())
    }

    @Test
    fun `main returning after a stop cuts off a worker started after the request`() {
        val child = Child.start("stop, endless worker after the request, main returns")
        child.signal("TERM")

        val exit = child.finish()
        assertEquals(143, exit.code, exit.toString())
    }

    @Test
    fun `main returning after a stop cuts off a later worker and exits with the exitCode given`() {
        val child = Child.start("stop exit 0, endless worker after the request, main returns")
        child.signal("TERM")

        val exit = child.finish()
        assertEquals(0, exit.code, exit.toString())
    }

    @Test
    fun `main returning after a stop with a later worker still lets a slow daemon app hook finish`() {
        val child = Child.start("stop, slow daemon app hook, endless worker after the request, main returns")
        child.signal("TERM")

        val exit = child.finish()
        assertEquals(143, exit.code, exit.toString())
        assertEquals(listOf("main returns", "daemon hook finished"), exit.lines.drop(1), exit.toString())
    }

    @Test
    fun `main returning after a stop with a later worker still lets a slow app hook finish`() {
        val child = Child.start("stop, slow app hook, endless worker after the request, main returns")
        child.signal("TERM")

        val exit = child.finish()
        assertEquals(143, exit.code, exit.toString())
        assertEquals(listOf("main returns", "app hook finished"), exit.lines.drop(1), exit.toString())
    }

    @Test
    fun `a second request after a stop exits at once with its own code`() {
        val child = Child.start("stop, slow job")
        child.signal("TERM")
        child.awaitLine("stop requested")
        child.signal(secondRequest.signal)

        val exit = child.finish()
        assertTrue("rest of the job" !in exit.lines, exit.toString())
        assertEquals(secondRequest.code, exit.code, exit.toString())
    }

    @Test
    fun `a stop and a handler share the one install`() {
        val stopFirst = Child.start("stop then handler", awaitReady = false).finish()
        assertEquals(listOf("null", "AlreadyInstalled"), stopFirst.lines, stopFirst.toString())

        val handlerFirst = Child.start("handler then stop", awaitReady = false).finish()
        assertEquals(listOf("null", "AlreadyInstalled"), handlerFirst.lines, handlerFirst.toString())
    }

    @Test
    fun `a second install is AlreadyInstalled`() {
        val exit = Child.start("twice", awaitReady = false).finish()

        assertEquals(listOf("null", "AlreadyInstalled"), exit.lines, exit.toString())
    }

    @Test
    fun `a Reserved install leaves no shutdown hook behind`() {
        val exit = Child.start("reserved, hook", jvmOptions = listOf("-Xrs"), awaitReady = false).finish()

        assertEquals(listOf(reservedUnderXrs, "no hook"), exit.lines, exit.toString())
    }

    @Test
    fun `installing while the JVM shuts down answers AlreadyShuttingDown and replaces no signal handler`() {
        val exit = Child.start("install during exit", awaitReady = false).finish()

        assertEquals(listOf("AlreadyShuttingDown", "TERM untouched"), exit.lines, exit.toString())
    }

    @Test
    fun `under -Xrs the JVM keeps every request for itself`() {
        val exit = Child.start("reserved", jvmOptions = listOf("-Xrs"), awaitReady = false).finish()

        assertEquals(listOf(reservedUnderXrs), exit.lines, exit.toString())
    }
}

internal class Child(private val process: Process, private val stderrFile: File) {
    private val stdout = process.inputStream.bufferedReader()
    private val stdin = process.outputStream.bufferedWriter()
    private val seen = mutableListOf<String>()
    private val killed = AtomicBoolean(false)

    init {
        // A deadline for every read: killing the child ends its output, so a blocked read returns.
        Thread {
            if (!process.waitFor(60, TimeUnit.SECONDS)) {
                killed.set(true)
                process.destroyForcibly()
            }
        }.apply { isDaemon = true }.start()
    }

    fun awaitLine(expected: String) = awaitLine(expected) { it == expected }

    fun awaitLine(
        description: String,
        matches: (String) -> Boolean,
    ) {
        while (true) {
            val line = stdout.readLine() ?: run {
                val ended = if (killed.get()) "was killed after 60 s" else "ended"
                fail("the child $ended before printing \"$description\": $seen\n${stderrFile.readText()}")
            }
            seen += line
            if (matches(line)) return
        }
    }

    fun signal(name: String) {
        if (hostOs == HostOs.Windows) {
            // No kill reaches a Windows JVM: the child raises the signal on itself, which reaches the same handler.
            stdin.write("raise $name\n")
            stdin.flush()
            return
        }
        val kill = ProcessBuilder("kill", "-s", name, process.pid().toString()).inheritIO().start()
        check(kill.waitFor() == 0) { "kill -s $name failed" }
    }

    fun finish(): Exit {
        // Read first: a child whose output outgrows the pipe, such as a thread dump, cannot exit before it is read.
        // The watchdog ends a child that never exits, which ends this read.
        val rest = stdout.readLines()
        if (killed.get() || !process.waitFor(30, TimeUnit.SECONDS)) {
            process.destroyForcibly().waitFor()
            fail("the child did not exit: ${seen + rest}\n${stderrFile.readText()}")
        }
        val exit = Exit(process.exitValue(), seen + rest, stderrFile.readText())
        stderrFile.delete()
        return exit
    }

    data class Exit(val code: Int, val lines: List<String>, val stderr: String)

    companion object {
        fun start(
            mode: String,
            jvmOptions: List<String> = emptyList(),
            ignoredAtStart: String? = null,
            awaitReady: Boolean = true,
        ): Child {
            val command = javaCommand(ShutdownChild::class, mode, jvmArgs = jvmOptions)
            // An ignored signal stays ignored across exec, which is all nohup does to SIGHUP.
            val launch = if (ignoredAtStart != null) {
                listOf("sh", "-c", "trap '' $ignoredAtStart; exec \"$@\"", "sh") + command
            } else {
                command
            }
            val stderrFile = File.createTempFile("kern-process-child", ".err").apply { deleteOnExit() }
            val process = ProcessBuilder(launch).redirectError(stderrFile).start()
            return Child(process, stderrFile).also { if (awaitReady) it.awaitLine("ready") }
        }
    }
}

// The JVM on Windows raises SIGTERM for a console close, a logoff and a shutdown, so no hangup can reach it.
private const val NO_SIGHUP = "skipped: the JVM on Windows has no SIGHUP"

// Its TERM is a console close, a logoff or a shutdown, none of which a Windows process can switch off.
private const val NO_IGNORED_TERMINATE = "skipped: a terminate cannot be ignored on Windows"

// Windows keeps a Ctrl-C switched off in the console, which raise bypasses; ShutdownMingwTest sends a real one.
private const val NO_IGNORED_CTRL_C = "skipped: a Ctrl-C switched off at start lives in the Windows console"
