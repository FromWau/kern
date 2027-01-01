package com.fromwau.kern.crash.screen

import android.app.ActivityManager
import android.app.ActivityManager.RunningAppProcessInfo
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Process
import android.util.Log
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Saves the first crash of this process, opens [CrashActivity] for it where this is the app's main process, and hands
 * every crash to [previous].
 */
internal class CrashHandler(
    private val context: Context,
    private val isMainProcess: Boolean,
    private val previous: Thread.UncaughtExceptionHandler?,
) : Thread.UncaughtExceptionHandler {
    private val isFirst = AtomicBoolean(true)
    private val isHandled = CountDownLatch(1)

    /** Let go at the first throw, so that a full heap has room to save the report and open the screen. */
    private val reserve = AtomicReference<ByteArray?>(ByteArray(reservedBytes()))

    /** Made ahead, which loads [CrashActivity] and what it is built on while there is memory for that. */
    private val screen = Intent(context, CrashActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        .putCrashedProcess(Process.myPid())

    // Nullable, as Kotlin checks other parameters first, and that check's text needs memory a full heap may not have.
    @Suppress("WRONG_TYPE_FOR_JAVA_OVERRIDE")
    override fun uncaughtException(
        thread: Thread?,
        thrown: Throwable?,
    ) {
        reserve.set(null)
        if (thread == null || thrown == null) return
        handle(thrown)
        if (!passOn(thread, thrown)) endProcess()
    }

    private fun handle(thrown: Throwable) {
        try {
            if (isFirst.getAndSet(false)) saveAndShow(thrown) else awaitFirst()
        } catch (e: Throwable) {
            // Whatever fails here, a full heap included, the previous handler still has to end the process.
            complain(e) { "the crash screen could not be opened" }
        } finally {
            isHandled.countDown()
        }
    }

    /** Whether [previous] took the crash, which then decides about the end of the process. */
    private fun passOn(
        thread: Thread,
        thrown: Throwable,
    ): Boolean {
        if (previous == null) return false
        return try {
            previous.uncaughtException(thread, thrown)
            true
        } catch (e: Throwable) {
            // Android ignores it, and the app's next start could land in this process, its main thread dead.
            complain(e) { "the crash handler that was there before failed" }
            complain(thrown) { "the crash it was given" }
            false
        }
    }

    private fun endProcess() {
        try {
            Process.killProcess(Process.myPid())
        } finally {
            System.exit(CRASHED)
        }
    }

    private fun saveAndShow(thrown: Throwable) {
        val app = Installed.app ?: return
        val store = Installed.store ?: return
        if (Installed.isShowingReport) {
            // Kept, a report that crashes the gate would do so at every start.
            store.clear()
            return
        }
        val crash = app.recordCrash(store, thrown)
        val isFullReportSaved = crash.saved === crash.report
        if (!isFullReportSaved) complain { "the full crash report could not be saved" }
        // The screen takes over the app's task, which a crash in another process leaves intact.
        if (!isMainProcess || !mayShow()) return
        if (!isFullReportSaved) handOver(crash.report)
        context.startActivity(screen)
    }

    private fun handOver(report: CrashReport) {
        try {
            screen.putUnsavedReport(report)
        } catch (e: Throwable) {
            // Without it the screen shows what the store kept.
            complain(e) { "the full crash report could not be handed over" }
        }
    }

    /** The previous handler ends the process, which would cut off the thread that still saves the first crash. */
    private fun awaitFirst() {
        val _ = isHandled.await(FIRST_CRASH_SECONDS, TimeUnit.SECONDS)
    }

    // Inline, so that the text is loaded inside the try as well: on a full heap even that can throw.
    private inline fun complain(
        cause: Throwable? = null,
        message: () -> String,
    ) {
        try {
            val _ = Log.e("kern", message(), cause)
        } catch (_: Throwable) {
            // Out of memory even for that.
        }
    }

    // From Android 10 on the system itself refuses an activity to an app the user does not see.
    private fun mayShow(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) return true
        val state = RunningAppProcessInfo()
        ActivityManager.getMyMemoryState(state)
        return state.importance == RunningAppProcessInfo.IMPORTANCE_FOREGROUND ||
            state.importance == RunningAppProcessInfo.IMPORTANCE_VISIBLE
    }

    private companion object {
        const val FIRST_CRASH_SECONDS = 5L

        /** The exit status Android's own handler ends a crashed process with. */
        const val CRASHED = 10

        /** What saving the largest report and opening the screen take. */
        const val WORKING_BYTES = 2 * 1024 * 1024

        /** From Android 12 on, one that had to collect garbage fails with under 1% of the heap free: that on top. */
        fun reservedBytes(): Int = WORKING_BYTES + (Runtime.getRuntime().maxMemory() / 64).toInt()
    }
}
