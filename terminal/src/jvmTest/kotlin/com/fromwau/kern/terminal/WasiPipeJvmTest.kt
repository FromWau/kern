package com.fromwau.kern.terminal

import com.fromwau.kern.test.support.WasiRuntime
import java.io.File
import java.io.InputStream
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.fail

/**
 * Runs `src/wasmWasiPipeChild`, which writes 256 KiB, four times what a Linux pipe holds, to one stream and reports
 * each write on the other, into a pipe this test leaves unread until the child's writes stop: the pipe is full.
 */
class WasiPipeJvmTest {
    @Test
    fun `a write into a full pipe under Node waits for the reader and every byte arrives`() {
        assertEquals(Run(0, "written", WRITTEN), drained(WasiRuntime.Node.command(child), Stream.Out))
    }

    @Test
    fun `a write into a full pipe under Node whose reader goes is BrokenPipe`() {
        assertEquals(Run(0, "BrokenPipe(stream=Out)", 4), closed(WasiRuntime.Node.command(child), Stream.Out))
    }

    @Test
    fun `standard error into a full pipe under Node waits for the reader and every byte arrives`() {
        assertEquals(Run(0, "written", WRITTEN), drained(WasiRuntime.Node.command(child), Stream.Err))
    }

    @Test
    fun `a write into a full pipe under wasmtime waits for the reader and every byte arrives`() {
        assertEquals(Run(0, "written", WRITTEN), drained(WasiRuntime.Wasmtime.command(child), Stream.Out))
    }

    @Test
    fun `a write into a full pipe under wasmtime whose reader goes is Refused as InputOutput`() {
        assertEquals(
            Run(0, "Refused(stream=Out, cause=InputOutput, errno=29)", 4),
            closed(WasiRuntime.Wasmtime.command(child), Stream.Out),
        )
    }

    private data class Run(val code: Int, val report: String, val bytesRead: Int)

    private val child = env("KERN_TERMINAL_WASI_PIPE_CHILD")

    private fun env(name: String): String =
        System.getenv(name) ?: fail("$name is not set: run the tests through Gradle")

    private fun drained(command: List<String>, stream: Stream): Run = run(command, stream) { it.readBytes().size }

    private fun closed(command: List<String>, stream: Stream): Run =
        run(command, stream) { output -> output.readNBytes(4).size.also { output.close() } }

    private fun run(command: List<String>, stream: Stream, read: (InputStream) -> Int): Run {
        val report = File.createTempFile("kern-wasi-pipe", ".report").apply { deleteOnExit() }
        // Any argument makes the child write to standard error and report on standard output.
        val process = when (stream) {
            Stream.Out -> ProcessBuilder(command).redirectError(report)
            Stream.Err -> ProcessBuilder(command + "err").redirectOutput(report)
        }.start()
        // A deadline for the reads below: killing the child ends its output.
        val watchdog = Thread { if (!process.waitFor(60, TimeUnit.SECONDS)) process.destroyForcibly() }
        watchdog.isDaemon = true
        watchdog.start()
        try {
            awaitFull(process, report)
            // The stalled write meets the full pipe: one that fails ends the child within this grace.
            val _ = process.waitFor(GRACE_MILLISECONDS, TimeUnit.MILLISECONDS)
            val bytesRead = read(if (stream == Stream.Out) process.inputStream else process.errorStream)
            if (!process.waitFor(60, TimeUnit.SECONDS)) fail("${command.first()} did not end within 60 s")
            return Run(process.exitValue(), report.readLines().last { it.isNotBlank() }.trim(), bytesRead)
        } finally {
            process.destroyForcibly()
            report.delete()
        }
    }

    /** Waits until the started child stalls before writing everything: each host's pipe holds a size of its own. */
    private fun awaitFull(process: Process, report: File) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(50)
        var reported = report.readLines()
        var changedAt = System.nanoTime()
        while ("started" !in reported || System.nanoTime() - changedAt < STALL_NANOSECONDS) {
            if (!process.isAlive) fail("the child ended before it filled the pipe: ${report.readText()}")
            if (System.nanoTime() > deadline) fail("the child did not fill the pipe within 50 s")
            Thread.sleep(10)
            val now = report.readLines()
            if (now != reported) {
                reported = now
                changedAt = System.nanoTime()
            }
        }
        if ("written" in reported) fail("the child wrote all $WRITTEN bytes unread, so the pipe never filled")
    }
}

private const val WRITTEN = 64 * 4096
private const val GRACE_MILLISECONDS = 500L
private const val STALL_NANOSECONDS = 1_000_000_000L
