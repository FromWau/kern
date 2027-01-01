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
import kotlin.system.exitProcess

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

    override fun uncaughtException(thread: Thread, thrown: Throwable) {
        try {
            if (isFirst.getAndSet(false)) saveAndShow(thrown) else awaitFirst()
        } catch (e: Throwable) {
            // Whatever fails here, a full heap included, the previous handler still has to end the process.
            complain("the crash screen could not be opened", e)
        } finally {
            isHandled.countDown()
        }
        if (previous != null) {
            try {
                previous.uncaughtException(thread, thrown)
                return
            } catch (e: Throwable) {
                // Android ignores it, and the app's next start could land in this process, its main thread dead.
                complain("the crash handler that was there before failed", e)
                complain("the crash it was given", thrown)
            }
        }
        Process.killProcess(Process.myPid())
        exitProcess(CRASHED)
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
        if (!isFullReportSaved) complain("the full crash report could not be saved")
        // The screen takes over the app's task, which a crash in another process leaves intact.
        if (!isMainProcess || !mayShow()) return
        val screen = Intent(context, CrashActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            .putCrashedProcess(Process.myPid())
        if (!isFullReportSaved) screen.putUnsavedReport(crash.report)
        context.startActivity(screen)
    }

    /** The previous handler ends the process, which would cut off the thread that still saves the first crash. */
    private fun awaitFirst() {
        val _ = isHandled.await(FIRST_CRASH_SECONDS, TimeUnit.SECONDS)
    }

    private fun complain(
        message: String,
        cause: Throwable? = null,
    ) {
        try {
            val _ = Log.e("kern", message, cause)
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
    }
}
