package com.fromwau.kern.crash.screen

import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.hostOs
import com.fromwau.kern.test.support.Ended
import com.fromwau.kern.test.support.javaCommand
import com.fromwau.kern.test.support.runToEnd
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.time.TimeSource

private val RUN_LIMIT = 90.seconds
private val SECOND_RUN_LIMIT = 30.seconds

/** Each test crashes an app in a JVM of its own, on a display of its own. */
class CrashWindowTest {
    private val folder: File = Files.createTempDirectory("kern-crash-window").toFile()
    private val state = File(folder, "state")
    private val factsFile = File(folder, "facts.txt").apply { writeText("") }

    /** What the app noted, without the process ids. */
    private val facts: List<String> get() = factsFile.readLines().map { it.substringAfter(' ') }

    private val isReportOnDisk: Boolean get() = state.walk().any { it.name == "crash.json" }

    /**
     * Tells why a report is missing: a save that was cut off while it wrote leaves its `.tmp` file, and one the system
     * refused leaves none.
     */
    private val filesOnDisk: List<String> get() = state.walk().filter { it.isFile }.map { it.name }.toList()

    @AfterTest
    fun `end what is left and delete the folder`() {
        factsFile.readLines().map { it.substringBefore(' ').toLong() }.distinct().forEach { pid ->
            ProcessHandle.of(pid).ifPresent { val _ = it.destroyForcibly() }
        }
        val _ = folder.deleteRecursively()
    }

    private fun run(
        throwIn: ThrowIn,
        press: Press = Press.Quit,
        previous: Previous = Previous.Noting,
        save: Save = Save.AtOnce,
        installs: Int = 1,
        arguments: List<String> = emptyList(),
        jvmArgs: List<String> = emptyList(),
        hasArgumentFile: Boolean = false,
        hasDisplay: Boolean = true,
    ): Ended {
        val settings = mapOf(
            Setting.KERN_TEST_FACTS to factsFile.path,
            Setting.KERN_TEST_THROW to throwIn.name,
            Setting.KERN_TEST_PRESS to press.name,
            Setting.KERN_TEST_PREVIOUS to previous.name,
            Setting.KERN_TEST_INSTALLS to "$installs",
            Setting.KERN_TEST_SAVE to save.name,
        ).mapKeys { it.key.name }
        // macOS takes the state folder from the home alone; Skia unpacks itself there too, so that goes elsewhere.
        val home = if (hostOs == HostOs.Apple.MacOs) listOf("-Duser.home=$state") else emptyList()
        val skia = listOf("-Dskiko.renderApi=SOFTWARE", "-Dskiko.data.path=${File(folder, "skiko")}")
        val headless = if (hasDisplay) emptyList() else listOf("-Djava.awt.headless=true")
        val allJvmArgs = home + skia + headless + jvmArgs
        val command = javaCommand(CrashingApp::class, *arguments.toTypedArray(), jvmArgs = allJvmArgs)
        val start = { display: Map<String, String?> ->
            runToEnd(
                command = if (hasArgumentFile) command.withArgumentFile() else command,
                timeout = RUN_LIMIT,
                environment = settings + display + mapOf("XDG_STATE_HOME" to state.path, "LOCALAPPDATA" to state.path),
            )
        }
        return if (hasDisplay) withDisplay(start) else start(emptyMap())
    }

    private fun List<String>.withArgumentFile(): List<String> {
        val file = File(folder, ARGUMENT_FILE)
        file.writeText(drop(1).joinToString("\n") { "\"${it.replace("\\", "\\\\").replace("\"", "\\\"")}\"" })
        return listOf(first(), "@$file")
    }

    private fun assertShownAndQuit(
        ended: Ended,
        saved: String = "$STATE_EXCEPTION boom",
        previous: List<String> = listOf("previous boom"),
    ) {
        val all = "$facts\n${ended.output}"
        assertEquals(1, ended.code, all)
        assertEquals(previous, facts.filter { it.startsWith("previous") }.sorted(), all)
        assertEquals(listOf("windows [$CRASH_WINDOW]"), facts.filter { it.startsWith("windows") }, all)
        assertEquals(listOf("saved $saved"), facts.filter { it.startsWith("saved") }, all)
        assertFalse(isReportOnDisk, "the report is still there after Quit")
    }

    /** When the report in the window says the app crashed, and the time [CrashingApp] had before or else saved. */
    private fun timesOf(ended: Ended): Pair<Instant, Instant> {
        val all = "$facts\n${ended.output}"
        val times = facts.single { it.startsWith(TIMES) }.removePrefix(TIMES).split(' ').map { Instant.parseOrNull(it) }
        return assertNotNull(times[0], all) to assertNotNull(times[1], all)
    }

    @Test
    fun `a throw before the first window`() {
        val ended = run(ThrowIn.Main)
        assertShownAndQuit(ended)
        val times = timesOf(ended)
        assertEquals(times.first, times.second, "the window and the saved report differ")
    }

    @Test
    fun `a report built again after a save that never ends keeps the time of the first one`() {
        val times = timesOf(run(ThrowIn.Main, save = Save.Never))
        assertEquals(times.first, times.second, "the window and the report given to the store differ")
    }

    @Test
    fun `a report that could not be built has the time from before the handler waited for it`() {
        val times = timesOf(run(ThrowIn.StuckMessage))
        assertTrue(times.first <= times.second, "${times.first} is after the message was read at ${times.second}")
    }

    @Test
    fun `a throw in the first composition`() = assertShownAndQuit(run(ThrowIn.Composition))

    @Test
    fun `a throw in a later composition`() = assertShownAndQuit(run(ThrowIn.LaterComposition))

    @Test
    fun `a throw in an effect`() = assertShownAndQuit(run(ThrowIn.Effect))

    @Test
    fun `a throw in launch`() = assertShownAndQuit(run(ThrowIn.Launch))

    @Test
    fun `a throw on a daemon thread keeps the process for its window`() =
        assertShownAndQuit(run(ThrowIn.DaemonThread))

    @Test
    fun `two threads that throw at once get one window and both reach the previous handler`() {
        val ended = run(ThrowIn.TwoThreads)
        val saved = facts.single { it.startsWith("saved") }.removePrefix("saved ")
        assertContains(listOf("$STATE_EXCEPTION one", "$STATE_EXCEPTION two"), saved)
        assertShownAndQuit(ended, saved = saved, previous = listOf("previous one", "previous two"))
    }

    @Test
    fun `a full stack`() = assertShownAndQuit(
        run(ThrowIn.FullStack),
        saved = "java.lang.StackOverflowError null",
        previous = listOf("previous null"),
    )

    @Test
    fun `a heap that stays full until the window shows saves the report and ends`() {
        val ended = run(ThrowIn.FullHeap, jvmArgs = listOf("-Xmx128m"))
        assertEquals(1, ended.code, "$facts\n${ended.output}")
        // Whether a window still fits in the heap is open, and only its Quit deletes the report.
        val wasSaved = isReportOnDisk || facts.any { it.startsWith("saved java.lang.OutOfMemoryError") }
        assertTrue(wasSaved, "$facts\n${ended.output}")
    }

    @Test
    fun `a previous handler that throws leaves the trace on standard error and the window shows`() {
        val ended = run(ThrowIn.Main, previous = Previous.Throwing)
        assertShownAndQuit(ended)
        assertContains(ended.output, "$STATE_EXCEPTION: boom")
    }

    @Test
    fun `a previous handler that never returns does not keep the window away`() =
        assertShownAndQuit(run(ThrowIn.Effect, previous = Previous.Stuck))

    @Test
    fun `a UI thread that goes on throwing at a stuck previous handler leaves the window usable`() {
        val ended = run(ThrowIn.Timer, previous = Previous.Stuck)
        val all = "$facts\n${ended.output}"
        assertEquals(1, ended.code, all)
        assertEquals(listOf("windows [$CRASH_WINDOW]"), facts.filter { it.startsWith("windows") }, all)
        // One wait for the previous handler is 2 seconds, so a UI thread that waits even twice is over this.
        val answeredIn = facts.single { it.startsWith(ANSWERED) }.removePrefix(ANSWERED).toLong()
        assertTrue(answeredIn < 3_000, all)
        val reached = facts.count { it == "previous tick" }
        assertTrue(reached > 1, "the later throws did not reach the previous handler: $all")
        assertTrue(reached < 50, "a thread stays behind for each throw: $all")
        assertFalse(isReportOnDisk, "the report is still there after Quit")
    }

    @Test
    fun `without a previous handler the trace is on standard error`() {
        val ended = run(ThrowIn.Main, previous = Previous.None)
        assertShownAndQuit(ended, previous = emptyList())
        assertContains(ended.output, "Exception in thread \"main\" $STATE_EXCEPTION: boom")
    }

    @Test
    fun `a second install neither calls the previous handler twice nor opens a second window`() =
        assertShownAndQuit(run(ThrowIn.Main, installs = 2))

    @Test
    fun `a state folder that cannot be made still shows the window`() {
        state.writeText("a file where the folder should be")
        assertShownAndQuit(run(ThrowIn.Main), saved = "null null")
    }

    @Test
    fun `Restart starts the app again with its arguments once the first process is gone`() {
        assumeTrue(hostOs != HostOs.Windows, "Windows gives no arguments to start the app again with")
        val all = listOf("--flag", "", "two words")
        // With an empty one Java gives none at all on macOS, which the test below is about.
        val arguments = if (hostOs == HostOs.Apple.MacOs) all.filter { it.isNotEmpty() } else all
        val ended = run(ThrowIn.Effect, press = Press.Restart, arguments = arguments)
        assertEquals(0, ended.code, "$facts\n${ended.output}")
        val deadline = TimeSource.Monotonic.markNow() + SECOND_RUN_LIMIT
        while (facts.none { it.startsWith("second run") } && deadline.hasNotPassedNow()) Thread.sleep(50)
        assertEquals("second run, first alive false, arguments $arguments", facts.last(), ended.output)
        assertEquals(2, facts.count { it == "start" })
        assertFalse(isReportOnDisk, "the report is still there after Restart")
    }

    @Test
    fun `macOS has no Restart for an app started with an empty argument`() {
        assumeTrue(hostOs == HostOs.Apple.MacOs, "Linux gives the empty argument too")
        val ended = run(ThrowIn.Effect, press = Press.Restart, arguments = listOf("--flag", ""))
        assertContains(facts, "previous no Restart", ended.output)
        assertEquals(1, facts.count { it == "start" }, "$facts\n${ended.output}")
    }

    @Test
    fun `a Restart that cannot work any more keeps the report for the next start`() {
        assumeTrue(hostOs != HostOs.Windows, "Windows gives no arguments to start the app again with")
        val ended = run(ThrowIn.Main, press = Press.RestartWithoutArgumentFile, hasArgumentFile = true)
        assertEquals(1, ended.code, "$facts\n${ended.output}")
        assertContains(facts, "windows [$CRASH_WINDOW]")
        assertEquals(1, facts.count { it == "start" }, "$facts")
        assertTrue(isReportOnDisk, "no report for the next start\n${ended.output}")
    }

    @Test
    fun `an app window that opens after the crash window stays hidden`() {
        val ended = run(ThrowIn.SlowStart)
        val appWindow = facts.filter { it.startsWith("app window") }
        assertEquals(listOf("app window opened", "app window showing false, again true"), appWindow, ended.output)
        assertShownAndQuit(ended)
    }

    @Test
    fun `a crash window the app closed ends the process and keeps the report`() {
        val ended = run(ThrowIn.Main, press = Press.DisposeWindows)
        assertEquals(1, ended.code, "$facts\n${ended.output}")
        assertContains(facts, "windows [$CRASH_WINDOW]")
        assertTrue(isReportOnDisk, "no report for the next start")
    }

    @Test
    fun `a throw in the crash window ends the process and keeps the report`() {
        val ended = run(ThrowIn.Main, press = Press.Throw)
        assertEquals(1, ended.code, "$facts\n${ended.output}")
        assertEquals(1, facts.count { it == "window about to throw" }, "$facts")
        assertTrue(isReportOnDisk, "no report for the next start")
    }

    @Test
    fun `without a display the process ends and keeps the report`() {
        val ended = run(ThrowIn.Main, hasDisplay = false)
        assertEquals(1, ended.code, "$facts\n${ended.output}")
        assertEquals(listOf("start", "previous boom"), facts)
        assertTrue(isReportOnDisk, "no report for the next start, only $filesOnDisk\n${ended.output}")
    }

    @Test
    fun `without a display a save slower than the handler waits still keeps the report`() {
        val ended = run(ThrowIn.Main, save = Save.Late, hasDisplay = false)
        assertEquals(1, ended.code, "$facts\n${ended.output}")
        assertEquals(listOf("start", "previous boom"), facts)
        assertTrue(isReportOnDisk, "the process ended before the save did, and left $filesOnDisk\n${ended.output}")
    }

    @Test
    fun `without a display a save that never ends does not keep the process`() {
        val ended = run(ThrowIn.Main, save = Save.Never, hasDisplay = false)
        assertEquals(1, ended.code, "$facts\n${ended.output}")
        assertEquals(listOf("start", "previous boom"), facts)
    }

    @Test
    fun `a save that ends after Quit does not put the report back`() {
        val ended = run(ThrowIn.Main, save = Save.WhileEnding)
        assertEquals(1, ended.code, "$facts\n${ended.output}")
        assertContains(facts, "windows [$CRASH_WINDOW]")
        assertTrue(facts.any { it.startsWith(LATE_SAVE) }, "nothing was saved after Quit: $facts\n${ended.output}")
        assertFalse(isReportOnDisk, "the next start shows a report the user is done with: $facts")
    }

    @Test
    fun `the gate shows a waiting report in its own window before the app`() {
        val ended = run(ThrowIn.Nowhere)
        assertEquals(0, ended.code, "$facts\n${ended.output}")
        assertEquals(
            listOf(
                "start",
                "windows [$CRASH_WINDOW]",
                "saved $STATE_EXCEPTION earlier",
                "app shown, saved null, report showing false",
            ),
            facts.filterNot { it.startsWith(TIMES) },
        )
    }

    @Test
    fun `a saved report whose screen throws is gone at the next start`() {
        val ended = run(ThrowIn.Nowhere, press = Press.Throw)
        assertEquals(1, ended.code, "$facts\n${ended.output}")
        assertEquals(listOf("start", "window about to throw", "previous the crash window threw"), facts)
        assertFalse(isReportOnDisk, "the next start would throw again")
    }

    @Test
    fun `a saved report whose screen throws on a full heap is gone at the next start`() {
        val ended = run(ThrowIn.SavedReportOnFullHeap, jvmArgs = listOf("-Xmx128m"), hasDisplay = false)
        assertEquals(1, ended.code, "$facts\n${ended.output}")
        assertEquals(listOf("start", "previous the saved report threw"), facts, ended.output)
        assertFalse(isReportOnDisk, "the next start would throw again")
    }

    @Test
    fun `a saved report whose screen throws leaves its trace where the handler in front throws too`() {
        val ended = run(ThrowIn.Nowhere, press = Press.Throw, previous = Previous.ThrowingInFront)
        assertEquals(1, ended.code, "$facts\n${ended.output}")
        assertContains(ended.output, "$STATE_EXCEPTION: the crash window threw")
        assertContains(ended.output, "$STATE_EXCEPTION: the previous handler threw")
        assertFalse(isReportOnDisk, "the next start would throw again")
    }

    @Test
    fun `a crash elsewhere while the gate shows a report opens no second window and leaves no report`() {
        val ended = run(ThrowIn.Nowhere, press = Press.ThrowOnThread)
        assertEquals(1, ended.code, "$facts\n${ended.output}")
        assertEquals(listOf("start", "window shown", "previous elsewhere"), facts)
        assertFalse(isReportOnDisk, "the next start would show a report again")
    }

    private companion object {
        const val STATE_EXCEPTION = "java.lang.IllegalStateException"
    }
}
