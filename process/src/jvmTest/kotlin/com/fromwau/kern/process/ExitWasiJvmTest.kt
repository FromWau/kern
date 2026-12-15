package com.fromwau.kern.process

import com.fromwau.kern.test.support.WasiRuntime
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.fail

/** Runs `src/wasmWasiExitChild`, whose `suspend fun main` prints "exiting" and exits with 3. */
class ExitWasiJvmTest {
    @Test
    fun `exit in a suspend main ends wasmtime with the code and runs nothing after it`() {
        val run = run(WasiRuntime.Wasmtime.command(child))

        assertEquals(Exit(3, listOf("exiting")), run.exit, run.stderr)
    }

    @Test
    fun `exit in a suspend main ends Node with the code under a loader that turns returnOnExit off`() {
        val run = run(WasiRuntime.Node.command(child))

        assertEquals(Exit(3, listOf("exiting")), run.exit, run.stderr)
    }

    private data class Exit(val code: Int, val lines: List<String>)

    private class Run(val exit: Exit, val stderr: String)

    private val child = env("KERN_PROCESS_WASI_EXIT_CHILD")

    private fun env(name: String): String =
        System.getenv(name) ?: fail("$name is not set: run the tests through Gradle")

    private fun run(command: List<String>): Run {
        val stderr = File.createTempFile("kern-wasi-exit", ".err").apply { deleteOnExit() }
        val process = ProcessBuilder(command).redirectError(stderr).start()
        if (!process.waitFor(60, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            fail("${command.first()} did not end within 60 s")
        }
        val lines = process.inputStream.bufferedReader().readLines()
        return Run(Exit(process.exitValue(), lines), stderr.readText())
    }
}
