package com.fromwau.kern.process

import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.fail

/** Runs `src/wasmWasiExitChild`, whose `suspend fun main` prints "exiting" and exits with 3. */
class ExitWasiJvmTest {
    @Test
    fun `exit in a suspend main ends wasmtime with the code and runs nothing after it`() {
        val run = run(env("KERN_WASMTIME"), "run", "-W", "function-references,gc,exceptions", child)

        assertEquals(Exit(3, listOf("exiting")), run.exit, run.stderr)
    }

    @Test
    fun `exit in a suspend main ends Node with the code under a loader that turns returnOnExit off`() {
        val node = env("KERN_NODE")
        val run = run(node, "--disable-warning=ExperimentalWarning", "--input-type=module", "--eval", LOADER, child)

        assertEquals(Exit(3, listOf("exiting")), run.exit, run.stderr)
    }

    private data class Exit(val code: Int, val lines: List<String>)

    private class Run(val exit: Exit, val stderr: String)

    private val child = env("KERN_PROCESS_WASI_EXIT_CHILD")

    private fun env(name: String): String =
        System.getenv(name) ?: fail("$name is not set: run the tests through Gradle")

    private fun run(vararg command: String): Run {
        val stderr = File.createTempFile("kern-wasi-exit", ".err").apply { deleteOnExit() }
        val process = ProcessBuilder(*command).redirectError(stderr).start()
        if (!process.waitFor(60, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            fail("${command.first()} did not end within 60 s")
        }
        val lines = process.inputStream.bufferedReader().readLines()
        return Run(Exit(process.exitValue(), lines), stderr.readText())
    }
}

// The loader exit's KDoc shows, taking the module's path as its first argument.
private val LOADER = """
    import { WASI } from 'node:wasi';
    import { argv, env } from 'node:process';
    import { readFileSync } from 'node:fs';

    const wasi = new WASI({ version: 'preview1', args: argv.slice(1), env, returnOnExit: false });
    const module = new WebAssembly.Module(readFileSync(argv[1]));
    wasi.start(new WebAssembly.Instance(module, wasi.getImportObject()));
""".trimIndent()
