package com.fromwau.kern.crash.screen

import android.app.ActivityManager
import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process
import com.fromwau.kern.dirs.BaseDirsFactory
import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.map
import com.fromwau.kern.result.mapError
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Shows a crash in an activity in a process of its own, `:crash`. Create it first in your `Application.onCreate`, and
 * do nothing more there where [isCrashProcess] is true. `:crash` runs your Application class too, so what comes
 * before that line, such as `attachBaseContext`, its fields and what `super.onCreate()` injects, runs there as well.
 *
 * ```kotlin
 * class App : Application() {
 *     override fun onCreate() {
 *         super.onCreate()
 *         val crashScreens = CrashScreens(this)
 *         if (crashScreens.isCrashProcess) return
 *         crashScreens.install(CrashApp(AppId("com", "fromwau", "echo"), ownPackage = "com.fromwau.echo"))
 *             .onError { error -> log.w(error) { "no crash screen" } }
 *     }
 * }
 * ```
 *
 * @param context any Context of your app; only its application Context is kept.
 */
public actual class CrashScreens(context: Context) {
    // Null only while the Application itself is still being created.
    private val appContext: Context = context.applicationContext ?: context

    /** Whether this process only shows the crash screen, so your app's own setup is to be left out. */
    public actual val isCrashProcess: Boolean = appContext.runsCrashActivity()

    /**
     * Catches the first crash of this process from now on. The handler that was there before still runs after it, so a
     * crash reporter keeps working. Calling it again replaces [app]. In the process of the crash screen this does
     * nothing.
     *
     * A crash in your app's main process is shown at once. One in any other process of it leaves the app on the screen
     * alone, and [CrashGate] shows its report at the next start.
     */
    public actual fun install(app: CrashApp): EmptyResult<CrashScreenError> =
        install(app, mainProcess = appContext.applicationInfo.processName)

    /** The tests name a [mainProcess] of their own, as a crash in the package's real one would end the test run. */
    internal fun install(
        app: CrashApp,
        mainProcess: String,
    ): EmptyResult<CrashScreenError> {
        if (isCrashProcess) return Ok(Unit)
        return reportStore(appContext).map { store ->
            Installed.set(app, store)
            if (!isHandlerSet.getAndSet(true)) {
                val isMain = appContext.processNameOrNull() == mainProcess
                val previous = Thread.getDefaultUncaughtExceptionHandler()
                Thread.setDefaultUncaughtExceptionHandler(CrashHandler(appContext, isMain, previous))
            }
        }
    }
}

// One handler for the process, which reads what was installed last.
private val isHandlerSet = AtomicBoolean()

internal const val REPORT_FOLDER = "kern-crash-screen"

/** Where the crashed process saves its report and [CrashActivity] reads it, which never learns the app's id. */
internal fun reportStore(context: Context): Result<ReportStore, CrashScreenError> = BaseDirsFactory(context)
    .create()
    .mapError { CrashScreenError.NoFolder(it) }
    .map { FileReportStore(it.stateHome / REPORT_FOLDER) }

/** Asked of the merged manifest, as an app may give the activity, or itself, a process of another name. */
private fun Context.runsCrashActivity(): Boolean = try {
    val activity = packageManager.getActivityInfo(ComponentName(this, CrashActivity::class.java), 0)
    activity.processName == processNameOrNull()
} catch (_: PackageManager.NameNotFoundException) {
    false
}

private fun Context.processNameOrNull(): String? {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) return Application.getProcessName()
    return getSystemService(ActivityManager::class.java)
        .runningAppProcesses
        ?.firstOrNull { it.pid == Process.myPid() }
        ?.processName
}
