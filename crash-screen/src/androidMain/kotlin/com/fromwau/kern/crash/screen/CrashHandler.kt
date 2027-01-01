package com.fromwau.kern.crash.screen

import android.app.ActivityManager
import android.app.ActivityManager.RunningAppProcessInfo
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Process
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.system.exitProcess

/** Saves the first crash of this process and opens [CrashActivity] for it, then hands every crash to [previous]. */
internal class CrashHandler(
    private val context: Context,
    private val previous: Thread.UncaughtExceptionHandler?,
) : Thread.UncaughtExceptionHandler {
    private val isFirst = AtomicBoolean(true)
    private val isHandled = CountDownLatch(1)

    override fun uncaughtException(thread: Thread, thrown: Throwable) {
        try {
            if (isFirst.getAndSet(false)) saveAndShow(thrown) else awaitFirst()
        } catch (_: Throwable) {
            // Whatever fails here, a full heap included, the previous handler still has to end the process.
        } finally {
            isHandled.countDown()
        }
        if (previous != null) {
            previous.uncaughtException(thread, thrown)
        } else {
            Process.killProcess(Process.myPid())
            exitProcess(CRASHED)
        }
    }

    private fun saveAndShow(thrown: Throwable) {
        val app = Installed.app ?: return
        val store = Installed.store ?: return
        val crash = recordCrash(store) { app.reportOf(thrown) }
        if (!mayShow()) return
        val screen = Intent(context, CrashActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            .putCrashedProcess(Process.myPid())
        if (!crash.isSaved) screen.putUnsavedReport(crash.report)
        context.startActivity(screen)
    }

    /** The previous handler ends the process, which would cut off the thread that still saves the first crash. */
    private fun awaitFirst() {
        val _ = isHandled.await(FIRST_CRASH_SECONDS, TimeUnit.SECONDS)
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
