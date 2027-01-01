package com.fromwau.kern.crash.screen

import java.io.File
import java.time.Duration
import java.time.Instant
import java.util.Optional
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime

class RelaunchTest {
    /** The program of this JVM, as the system names it. */
    private val java = ProcessHandle.current().info().command().get()

    private class Info(
        private val command: String?,
        private val arguments: List<String>?,
    ) : ProcessHandle.Info {
        override fun command(): Optional<String> = Optional.ofNullable(command)
        override fun commandLine(): Optional<String> = Optional.empty()
        override fun arguments(): Optional<Array<String>> = Optional.ofNullable(arguments?.toTypedArray())
        override fun startInstant(): Optional<Instant> = Optional.empty()
        override fun totalCpuDuration(): Optional<Duration> = Optional.empty()
        override fun user(): Optional<String> = Optional.empty()
    }

    @Test
    fun `the arguments Java gives are taken where the system has no command line`() {
        val command = relaunchCommand(Info("/opt/echo", listOf("--flag", "two words"))) { null }
        assertEquals(listOf("/opt/echo", "--flag", "two words"), command)
    }

    @Test
    fun `the command line of the system gives the arguments where Java has none`() {
        val command = relaunchCommand(Info("/usr/bin/java", null)) { listOf("java", "-cp", "app.jar", "Main", "") }
        assertEquals(listOf("/usr/bin/java", "-cp", "app.jar", "Main", ""), command)
    }

    @Test
    fun `the system goes before Java which loses what follows an empty argument`() {
        val command = relaunchCommand(Info("/usr/bin/java", listOf("Main"))) { listOf("java", "Main", "", "last") }
        assertEquals(listOf("/usr/bin/java", "Main", "", "last"), command)
    }

    @Test
    fun `no command where neither Java nor the system knows the arguments`() {
        assertNull(relaunchCommand(Info("/usr/bin/java", null)) { null })
    }

    @Test
    fun `no command where Java does not know it`() {
        assertNull(relaunchCommand(Info(null, listOf("a"))) { listOf("java", "a") })
    }

    @Test
    fun `a packaged app started without arguments is known by its launcher`() {
        assertEquals(listOf("C:\\My App\\echo.exe"), packagedCommandLine("C:\\My App\\echo.exe", "app.MainKt"))
        assertEquals(listOf("echo.exe"), packagedCommandLine("echo.exe", "app/app.MainKt"))
    }

    @Test
    fun `a packaged app that may have had arguments is not guessed at`() {
        assertNull(packagedCommandLine("echo.exe", "app.MainKt one"))
        assertNull(packagedCommandLine("echo.exe", null))
        assertNull(packagedCommandLine(null, "app.MainKt"))
    }

    @Test
    fun `a command line keeps its empty arguments`() {
        assertEquals(listOf("java", "", "b", ""), splitCommandLine("java\u0000\u0000b\u0000\u0000"))
        assertNull(splitCommandLine(""))
    }

    @Test
    fun `the environment goes on without the mark of the packaged launcher`() {
        val environment = mutableMapOf("_JPACKAGE_LAUNCHER" to "1", "HOME" to "/home/a")
        environment.prepareForRelaunch(ReplacedProcess(pid = 12, startedAt = 345))
        assertEquals(mapOf("HOME" to "/home/a", "KERN_CRASH_SCREEN_REPLACES" to "12:345"), environment)
    }

    @Test
    fun `a launcher mark the JVM started under again is filled for the launcher to drop the arguments of the JVM`() {
        val environment = mutableMapOf("_JPACKAGE_LAUNCHER" to "")
        environment.prepareForRelaunch(ReplacedProcess(pid = 12, startedAt = 345))
        assertEquals("0", environment["_JPACKAGE_LAUNCHER"])
    }

    @Test
    fun `a command can start where its program is an executable file`() {
        assertTrue(canStart(listOf(java, "Main"), appDir = null))
        assertFalse(canStart(listOf("$java (deleted)", "Main"), appDir = null))
        assertFalse(canStart(listOf(File(java).parent), appDir = null))
    }

    @Test
    fun `java cannot start with an argument file that is gone`() {
        val file = File.createTempFile("kern-arguments", ".txt")
        try {
            assertTrue(canStart(listOf(java, "@$file"), appDir = null))
        } finally {
            val _ = file.delete()
        }
        assertFalse(canStart(listOf(java, "@$file"), appDir = null))
        assertTrue(canStart(listOf(java, "Main", "@@$file"), appDir = null))
    }

    @Test
    fun `only java reads argument files`() {
        val program = File.createTempFile("kern-program", ".exe")
        try {
            assertTrue(program.setExecutable(true))
            assertTrue(canStart(listOf(program.path, "@someone"), appDir = null))
        } finally {
            val _ = program.delete()
        }
    }

    @Test
    fun `a program in an AppImage goes away with its process`() {
        val folder = File(java).parentFile
        assertFalse(canStart(listOf(java), appDir = folder.path))
        assertTrue(canStart(listOf(java), appDir = "${folder.path}x"))
    }

    @Test
    fun `a replaced process is read back from its text`() {
        listOf(ReplacedProcess(12, 345), ReplacedProcess(12, null)).forEach {
            assertEquals(it, ReplacedProcess.fromTextOrNull(it.toText()))
        }
        listOf("", "x", "12:", "12:x", "12:3:4").forEach { assertNull(ReplacedProcess.fromTextOrNull(it), it) }
    }

    @Test
    fun `waiting ends when the replaced process does`() {
        val child = ProcessBuilder(sleepCommand("1000")).start()
        try {
            val text = ReplacedProcess.of(child.toHandle()).toText()
            val waited = measureTime { awaitReplacedProcess(text, limit = 30.seconds) }
            // Not child.isAlive, which Java clears a moment after the system has let go of the process.
            assertFalse(ProcessHandle.of(child.pid()).isPresent, "still there after $waited")
            assertTrue(waited < 25.seconds, "waited $waited")
        } finally {
            val _ = child.destroyForcibly()
        }
    }

    @Test
    fun `waiting gives up on a process that stays`() {
        val child = ProcessBuilder(sleepCommand("60000")).start()
        try {
            val text = ReplacedProcess.of(child.toHandle()).toText()
            val waited = measureTime { awaitReplacedProcess(text, limit = 300.milliseconds) }
            assertTrue(child.isAlive)
            assertTrue(waited >= 300.milliseconds, "waited only $waited")
        } finally {
            val _ = child.destroyForcibly()
        }
    }

    @Test
    fun `a process that got the same number later is not waited for`() {
        val child = ProcessBuilder(sleepCommand("60000")).start()
        try {
            val own = ReplacedProcess.of(child.toHandle())
            val earlier = own.copy(startedAt = checkNotNull(own.startedAt) - 3_600_000)
            val waited = measureTime { awaitReplacedProcess(earlier.toText(), limit = 30.seconds) }
            assertTrue(waited < 15.seconds, "waited $waited")
        } finally {
            val _ = child.destroyForcibly()
        }
    }
}
