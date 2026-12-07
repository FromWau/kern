package com.fromwau.kern.exec

import java.nio.file.Path
import kotlin.io.path.readLines
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The JVM's protocol values against the #defines of the C sources the spawn helper is built from. */
class SpawnHelperProtocolJvmTest {
    private val sources = Path.of(checkNotNull(System.getProperty("kern.exec.nativeSources")) { "run through Gradle" })

    private val defines: Map<String, String> = listOf("helper/spawn_helper.c", "cinterop/kern_exec_child.h")
        .flatMap { sources.resolve(it).readLines() }
        .mapNotNull { DEFINE.matchEntire(it.trim()) }
        .associate { it.groupValues[1] to it.groupValues[2].removeSurrounding("\"") }

    private fun define(name: String): Int = defines.getValue(name).toInt()

    @Test
    fun `the protocol version and the refusal byte are the helper's`() {
        assertEquals(define("KERN_EXEC_HELPER_PROTOCOL"), SPAWN_HELPER_PROTOCOL)
        assertEquals(define("KERN_EXEC_HELPER_REFUSED"), SPAWN_HELPER_REFUSED)
    }

    @Test
    fun `the request's flags are the helper's`() {
        assertEquals(define("KERN_EXEC_NEW_SESSION"), SPAWN_NEW_SESSION)
        assertEquals(define("KERN_EXEC_HAS_DIRECTORY"), SPAWN_HAS_DIRECTORY)
    }

    @Test
    fun `the step numbers are the child's and its start step maps to no step`() {
        assertEquals(define("KERN_EXEC_STEP_CHDIR"), HELPER_STEP_DIRECTORY)
        assertEquals(define("KERN_EXEC_STEP_EXEC"), HELPER_STEP_PROGRAM)
        val start = define("KERN_EXEC_STEP_START")
        assertEquals(null, startStepOf(start, directory = HELPER_STEP_DIRECTORY, program = HELPER_STEP_PROGRAM))
    }

    @Test
    fun `a message the JVM sends fits the helper's buffer`() {
        assertTrue(HELPER_MESSAGE_BYTES <= define("KERN_EXEC_MESSAGE_BYTES"))
    }

    @Test
    fun `the helper's longest refusal fits the JVM's buffer`() {
        // The helper sends its refusal byte and at most its buffer less two bytes of reason.
        val longest = define("KERN_EXEC_REFUSAL_BYTES") - 1
        assertTrue(longest < HELPER_REFUSAL_BYTES)
    }

    private companion object {
        val DEFINE = Regex("""#define (KERN_EXEC_\w+) (\S+)""")
    }
}
