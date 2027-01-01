package com.fromwau.kern.crash.screen

import com.fromwau.kern.dirs.BaseDirs
import com.fromwau.kern.dirs.current
import com.fromwau.kern.fs.deleteRecursively
import com.fromwau.kern.fs.exists
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.test.support.ShellExit
import com.fromwau.kern.test.support.runShell
import com.fromwau.kern.test.support.shellQuoted
import platform.Foundation.NSBundle
import platform.posix.SIGABRT
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.uuid.Uuid

class CrashHookMacosTest {
    /** How a crashed run ended, and the report it left, if any. */
    private data class Crashed(val exit: ShellExit, val savedReport: CrashReport?) {
        val report: CrashReport get() = assertNotNull(savedReport, "no report, $exit")

        fun timesPrinted(text: String): Int = exit.output.split(text).size - 1
    }

    /** Runs [crash] in a process of its own, whose app no run before had, so its folder is missing at first. */
    private fun runUntil(crash: Crash): Crashed {
        val application = "kern-crash-test-${Uuid.random()}"
        val app = CrashApp(appIdOf(application), ownPackage = "com.fromwau.kern.crash.screen")
        val folder = app.stateFolder(BaseDirs.current().assertSuccess()).assertSuccess()
        assertFalse(folder.exists(), "$folder is there before the run")
        val self = NSBundle.mainBundle.executablePath ?: error("no path of this program")

        try {
            val exit = runShell(
                script = "exec env $CRASH=${crash.name} $CRASHING_APP=$application " +
                    "${self.shellQuoted()} --ktest_filter='*CrashingProgram*' 2>&1",
                limit = 30.seconds,
            )
            return Crashed(exit, FileReportStore(folder).load())
        } finally {
            val _ = folder.deleteRecursively()
        }
    }

    private fun assertAborted(crashed: Crashed) {
        assertEquals(-SIGABRT, crashed.exit.code, crashed.exit.output)
    }

    @Test
    fun `a plain throw leaves a report and ends the process`() {
        val crashed = runUntil(Crash.PlainThrow)

        assertAborted(crashed)
        assertEquals("first", crashed.report.app)
        assertEquals("kotlin.IllegalStateException", crashed.report.type)
        assertEquals("plain", crashed.report.message)
        assertTrue("IllegalStateException: plain" in crashed.report.trace, crashed.report.trace)
    }

    @Test
    fun `a throw in launch leaves a report and ends the process`() {
        val crashed = runUntil(Crash.ThrowInLaunch)

        assertAborted(crashed)
        assertEquals("kotlin.IllegalStateException", crashed.report.type)
        assertEquals("launched", crashed.report.message)
    }

    @Test
    fun `the hook that was there before runs once`() {
        val messages = mapOf(Crash.PlainThrow to "plain", Crash.ThrowInLaunch to "launched")
        messages.forEach { (val crash = key, val message = value) ->
            val crashed = runUntil(crash)

            assertEquals(1, crashed.timesPrinted(PREVIOUS_HOOK + message), "$crash: ${crashed.exit.output}")
        }
    }

    @Test
    fun `a second thread that crashes waits for the first and reports nothing`() {
        val crashed = runUntil(Crash.TwoThreads)

        assertAborted(crashed)
        assertEquals(2, crashed.timesPrinted(ABOUT_TO_THROW), crashed.exit.output)
        assertEquals(1, crashed.timesPrinted(PREVIOUS_HOOK), crashed.exit.output)
        // The hook was given the first crash, so a report of the second would name another message.
        assertEquals(1, crashed.timesPrinted(PREVIOUS_HOOK + crashed.report.message), crashed.exit.output)
    }

    @Test
    fun `a previous hook that throws still ends the process with the crash itself`() {
        val crashed = runUntil(Crash.PreviousHookThrows)

        assertAborted(crashed)
        assertEquals("plain", crashed.report.message)
        val uncaught = "Uncaught Kotlin exception: kotlin.IllegalStateException: plain"
        assertTrue(uncaught in crashed.exit.output, crashed.exit.output)
        assertTrue(PREVIOUS_HOOK_FAILURE in crashed.exit.output, crashed.exit.output)
    }

    @Test
    fun `a previous hook whose coroutine throws still runs to its end`() {
        val crashed = runUntil(Crash.PreviousHookLaunchesThrow)

        assertAborted(crashed)
        assertEquals("plain", crashed.report.message)
        assertEquals(1, crashed.timesPrinted(PREVIOUS_HOOK + "plain"), crashed.exit.output)
    }

    @Test
    fun `the report is saved before a previous hook that ends the process`() {
        val crashed = runUntil(Crash.PreviousHookEndsProcess)

        assertAborted(crashed)
        assertEquals("plain", crashed.report.message)
        assertEquals(1, crashed.timesPrinted(PREVIOUS_HOOK + "plain"), crashed.exit.output)
    }

    @Test
    fun `a second install replaces the app and keeps the previous hook`() {
        val crashed = runUntil(Crash.InstalledTwice)

        assertAborted(crashed)
        assertEquals("second", crashed.report.app)
        assertEquals(1, crashed.timesPrinted(PREVIOUS_HOOK), crashed.exit.output)
    }

    @Test
    fun `a crash while a saved report shows leaves no report`() {
        val crashed = runUntil(Crash.WhileReportShows)

        assertAborted(crashed)
        assertNull(crashed.savedReport)
        assertEquals(1, crashed.timesPrinted(PREVIOUS_HOOK + "plain"), crashed.exit.output)
    }

    @Test
    fun `a hook set later that calls the one before it gets the crash too`() {
        val crashed = runUntil(Crash.LaterHook)

        assertAborted(crashed)
        assertEquals("plain", crashed.report.message)
        assertEquals(1, crashed.timesPrinted(LATER_HOOK), crashed.exit.output)
        assertEquals(1, crashed.timesPrinted(PREVIOUS_HOOK), crashed.exit.output)
    }
}
