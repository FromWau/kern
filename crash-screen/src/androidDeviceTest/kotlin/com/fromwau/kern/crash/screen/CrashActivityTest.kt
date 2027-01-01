package com.fromwau.kern.crash.screen

import android.app.Activity
import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Intent
import android.os.Process
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.fromwau.kern.result.assertSuccess
import java.io.File
import kotlin.reflect.KClass
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import org.junit.AfterClass
import org.junit.BeforeClass

/** Crashes [TestActivity] for real, in its own process, and reads the screen as a user does. */
class CrashActivityTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    private val activities = context.getSystemService(ActivityManager::class.java)
    private val events = Events(context)
    private val store = reportStore(context).assertSuccess()
    private val folder = File(context.noBackupFilesDir, REPORT_FOLDER)

    @BeforeTest
    fun startClean() {
        endTestApp()
        val _ = folder.deleteRecursively()
        events.clear()
    }

    @AfterTest
    fun cleanUp() {
        device.setOrientationNatural()
        device.unfreezeRotation()
        endTestApp()
        val _ = folder.deleteRecursively()
    }

    @Test
    fun `a crash on the main thread is shown and ends the app through the previous handler`() =
        assertCrashIsShown(TestActivity.ON_MAIN)

    @Test
    fun `a crash on another thread is shown and ends the app through the previous handler`() =
        assertCrashIsShown(TestActivity.ON_THREAD)

    private fun assertCrashIsShown(crash: String) {
        val crashed = crash(crash)

        assertShows("boom $crash")
        assertShows("Quit")
        await("the previous handler ran") { PREVIOUS_RAN in events.all() }
        await("the crashed process ended") { !isAlive(crashed.pid) }
    }

    // On another thread: a process whose main thread is dead might be ended by Android as not responding.
    @Test
    fun `a previous handler that throws does not keep the crashed process alive`() {
        val crashed = crash(TestActivity.ON_THREAD, previousThrows = true)

        assertShows("boom ${TestActivity.ON_THREAD}")
        await("the previous handler ran") { PREVIOUS_RAN in events.all() }
        await("the crashed process ended") { !isAlive(crashed.pid) }
    }

    @Test
    fun `a heap that stays full still gets its report saved and shown and the process ended`() {
        val crashed = crashOnFullHeap()

        assertEquals("java.lang.OutOfMemoryError", store.load()?.type, "${exitsOf(crashed)}; ${events.all()}")
        assertShows("java.lang.OutOfMemoryError")
        assertShows("Quit")
    }

    /**
     * Tries again only where Android itself crashed before any handler ran. On a full heap its finalizer thread can,
     * and no way to fill the heap avoids that: Android gives that thread work at every garbage collection.
     */
    private fun crashOnFullHeap(): Start {
        repeat(FULL_HEAP_TRIES) { failed ->
            val crashed = crash(TestActivity.ON_FULL_HEAP)
            await("the crashed process ended") { !isAlive(crashed.pid) }
            val isHandled = store.load() != null || PREVIOUS_RAN in events.all()
            if (isHandled || !diedOfNativeCrash(crashed)) return crashed
            val _ = Log.w("kern", "Android itself crashed on the full heap, try ${failed + 1} of $FULL_HEAP_TRIES")
            startClean()
        }
        fail("Android itself crashed on the full heap in all $FULL_HEAP_TRIES tries")
    }

    /** Waits for the answer, as Android notes the cause only after the process ended. */
    private fun diedOfNativeCrash(crashed: Start): Boolean {
        val started = TimeSource.Monotonic.markNow()
        while (exitsOf(crashed).none { it.reason == ApplicationExitInfo.REASON_CRASH_NATIVE }) {
            if (started.elapsedNow() > EXIT_NOTED) return false
            Thread.sleep(50)
        }
        return true
    }

    private fun exitsOf(process: Start): List<ApplicationExitInfo> =
        activities.getHistoricalProcessExitReasons(context.packageName, process.pid, 0)

    @Test
    fun `two crashes at once show one screen and end the app`() {
        val crashed = crash(TestActivity.ON_TWO_THREADS)

        assertShows("boom ${TestActivity.ON_THREAD}")
        await("the crashed process ended") { !isAlive(crashed.pid) }
        assertEquals(1, tasksOf(CrashActivity::class))
        assertNotNull(store.load())
    }

    @Test
    fun `Restart starts the app in a new process and deletes the report`() {
        val crashed = crash(TestActivity.ON_MAIN)

        press("Restart")

        assertRestarted(crashed)
    }

    // A slow handler runs off the main thread in these tests: with the main thread stuck, Android ends the process as
    // not responding after 5 seconds, and UiAutomator reads no screen until then.
    @Test
    fun `Restart waits for a previous handler that takes four seconds`() {
        val crashed = crash(TestActivity.ON_THREAD, previousTakes = 4_000)

        pressRestartBeforeTheEndOf(crashed)

        assertRestarted(crashed)
        assertTrue(PREVIOUS_RAN in events.all(), "the previous handler was cut off")
    }

    @Test
    fun `Restart ends a crashed process whose previous handler takes too long`() {
        val crashed = crash(TestActivity.ON_THREAD, previousTakes = 15_000)

        pressRestartBeforeTheEndOf(crashed)

        assertRestarted(crashed)
        assertFalse(PREVIOUS_RAN in events.all(), "the previous handler was done, so nothing was cut off")
    }

    /** Without it the tests of Restart would pass where a release app's Restart does not wait. */
    @Test
    fun `the crashed process is hidden in proc as one of a release app is`() {
        val crashed = crash(TestActivity.ON_THREAD, previousTakes = 15_000)
        assertShows("Quit")

        assertTrue(isAlive(crashed.pid), "the crashed process ended early")
        val mount = File("/proc/mounts").readLines().firstOrNull { it.startsWith("proc ") }
        assertFalse(File("/proc/${crashed.pid}").exists(), "not hidden, with /proc mounted as: $mount")
    }

    @Test
    fun `a rotation while Restart waits does not stop it`() {
        val crashed = crash(TestActivity.ON_THREAD, previousTakes = 15_000)
        assertShows("Restart")
        val upright = device.displayRotation
        pressRestartBeforeTheEndOf(crashed)

        device.setOrientationLeft()

        await("the screen turned") { device.displayRotation != upright }
        assertTrue(isAlive(crashed.pid), "Restart was no longer waiting when the screen turned")
        assertRestarted(crashed)
    }

    private fun pressRestartBeforeTheEndOf(crashed: Start) {
        press("Restart")
        assertTrue(isAlive(crashed.pid), "the crashed process ended before Restart could wait for it")
    }

    private fun assertRestarted(crashed: Start) {
        assertShows(TestActivity.APP_TEXT)
        val restarted = events.starts().last { it.process == APP }
        assertNotEquals(crashed.pid, restarted.pid)
        assertFalse(restarted.oldOneLived, "the app started before its old process ended: ${events.all()}")
        assertNull(store.load())
        await("the crash screen closed") { tasksOf(CrashActivity::class) == 0 }
    }

    @Test
    fun `a rotation keeps the report on the screen`() {
        val _ = crash(TestActivity.ON_MAIN)
        assertShows("Quit")

        device.setOrientationLeft()

        assertShows("boom ${TestActivity.ON_MAIN}")
        assertShows("Quit")
    }

    @Test
    fun `isCrashProcess is true in the process of the screen alone`() {
        val _ = crash(TestActivity.ON_MAIN)
        assertShows("Quit")

        assertEquals(mapOf(APP to false, CRASH to true), events.starts().associate { it.process to it.isCrashProcess })
        assertFalse(CrashScreens(context).isCrashProcess)
    }

    @Test
    fun `install in the process of the screen catches nothing there`() {
        val _ = crash(TestActivity.ON_MAIN)
        assertShows("Quit")

        assertTrue(HANDLER_KEPT in events.all(), "${events.all()}")
    }

    @Test
    fun `a report left unread is shown by the gate at the next start`() {
        val crashed = crash(TestActivity.ON_MAIN)
        assertShows("Quit")
        await("the crashed process ended") { !isAlive(crashed.pid) }

        start(OtherActivity::class)
        await("the crash screen closed") { tasksOf(CrashActivity::class) == 0 }
        assertNotNull(store.load())
        start(TestActivity::class)

        assertShows("boom ${TestActivity.ON_MAIN}")
        press("Continue")
        assertShows(TestActivity.APP_TEXT)
        assertNull(store.load())
    }

    @Test
    fun `a crash in a process that is not the main one leaves the app open and is shown at the next start`() {
        val app = crash(TestActivity.IN_OTHER_PROCESS)
        await("the other process started") { events.starts().any { it.process == OTHER } }
        val other = events.starts().first { it.process == OTHER }
        await("the other process ended") { !isAlive(other.pid) }

        assertTrue(PREVIOUS_RAN in events.all())
        assertTrue(isAlive(app.pid))
        assertShows(TestActivity.APP_TEXT)
        assertNoCrashScreen()
        start(TestActivity::class)

        assertShows("boom ${TestActivity.IN_OTHER_PROCESS}")
        assertShows("Continue")
    }

    @Test
    fun `a crash while the gate shows a report deletes it and opens no second screen`() {
        val waiting = CrashReport("Test app", "Bug", "seen before", where = null, "the trace", recentLog = emptyList())
        assertTrue(store.save(waiting))

        val crashed = crash(TestActivity.ON_MAIN)
        await("the crashed process ended") { !isAlive(crashed.pid) }

        assertTrue(PREVIOUS_RAN in events.all())
        assertNull(store.load())
        assertNoCrashScreen()
    }

    private fun assertNoCrashScreen() {
        assertEquals(0, tasksOf(CrashActivity::class))
        assertFalse(events.starts().any { it.process == CRASH }, "${events.all()}")
    }

    @Test
    fun `Quit deletes the report and starts nothing`() {
        val _ = crash(TestActivity.ON_MAIN)

        press("Quit")

        assertClosed()
    }

    @Test
    fun `Back deletes the report and starts nothing`() {
        val _ = crash(TestActivity.ON_MAIN)
        assertShows("Quit")

        val _ = device.pressBack()

        assertClosed()
    }

    private fun assertClosed() {
        await("the crash screen closed") { tasksOf(CrashActivity::class) == 0 }
        assertNull(store.load())
        assertEquals(1, events.starts().count { it.process == APP })
    }

    @Test
    fun `a report that could not be saved is shown all the same`() {
        folder.writeText("a file where the folder belongs")

        val _ = crash(TestActivity.ON_MAIN)

        assertShows("boom ${TestActivity.ON_MAIN}")
        assertShows("Quit")
    }

    @Test
    fun `the activity closes itself where there is no report`() {
        start(CrashActivity::class)
        await("the process of the screen started") { events.starts().any { it.process == CRASH } }

        await("the crash screen closed") { tasksOf(CrashActivity::class) == 0 }
    }

    /** Starts the app, which crashes once it is visible, and answers the start of the process that did. */
    private fun crash(
        how: String,
        previousTakes: Long = 0,
        previousThrows: Boolean = false,
    ): Start {
        start(TestActivity::class) {
            val _ = putExtra(TestActivity.CRASH, how)
                .putExtra(TestActivity.PREVIOUS_TAKES, previousTakes)
                .putExtra(TestActivity.PREVIOUS_THROWS, previousThrows)
        }
        await("the app started") { events.starts().any { it.process == APP } }
        return events.starts().first { it.process == APP }
    }

    private fun start(activity: KClass<out Activity>, extras: Intent.() -> Unit = {}) {
        val intent = Intent(context, activity.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            .apply(extras)
        context.startActivity(intent)
    }

    private fun assertShows(text: String) {
        val found: Boolean? = device.wait(Until.hasObject(By.textContains(text)), TIMEOUT.inWholeMilliseconds)
        assertTrue(found == true, "'$text' is not on the screen; ${events.all()}")
    }

    private fun press(button: String) {
        assertShows(button)
        assertNotNull(device.findObject(By.text(button)), "no button '$button'").click()
    }

    private fun tasksOf(activity: KClass<out Activity>): Int =
        activities.appTasks.count { task ->
            ifItExists { task.taskInfo }?.topActivity?.className == activity.java.name
        }

    /** What [read] answers, or null where the task ended since it was listed. */
    private fun <T> ifItExists(read: () -> T): T? = try {
        read()
    } catch (_: IllegalArgumentException) {
        null
    }

    private fun endTestApp() {
        activities.appTasks.forEach { task -> val _ = ifItExists { task.finishAndRemoveTask() } }
        activities.runningAppProcesses.orEmpty()
            .filter { running -> listOf(APP, CRASH, OTHER).any { running.processName == context.packageName + it } }
            .forEach { process ->
                Process.killProcess(process.pid)
                await("${process.processName} ended") { !isAlive(process.pid) }
            }
    }

    private fun await(what: String, condition: () -> Boolean) {
        val started = TimeSource.Monotonic.markNow()
        while (!condition()) {
            assertTrue(started.elapsedNow() < TIMEOUT, "not within $TIMEOUT: $what; ${events.all()}")
            Thread.sleep(50)
        }
    }

    companion object {
        private val TIMEOUT = 20.seconds
        private val EXIT_NOTED = 5.seconds
        private const val FULL_HEAP_TRIES = 3

        // From the second crash in a minute on, Android's own dialog covers the screen and keeps the old process alive.
        @BeforeClass
        @JvmStatic
        fun hideAndroidsDialog() = shell("settings put global hide_error_dialogs 1")

        @AfterClass
        @JvmStatic
        fun showAndroidsDialog() = shell("settings delete global hide_error_dialogs")

        private fun shell(command: String) {
            val _ = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()).executeShellCommand(command)
        }
    }
}
