package com.fromwau.kern.crash.screen

import com.fromwau.kern.result.EmptyResult

/**
 * Catches the crashes of an app, saves a report of each and shows it to the user. Only platform code constructs one,
 * because Android's needs a `Context`:
 *
 * ```kotlin
 * val crashScreens = CrashScreens(this)     // Android, in Application.onCreate; CrashScreens() elsewhere
 * if (crashScreens.isCrashProcess) return   // Android only: this process just shows the screen
 * crashScreens.install(CrashApp(AppId("com", "fromwau", "echo"), ownPackage = "com.fromwau.echo"))
 *     .onError { error -> log.w(error) { "no crash screen" } }
 * ```
 *
 * Put the app's content inside [CrashGate] as well: it shows a report that is still waiting from the last run.
 */
public expect class CrashScreens {
    /**
     * Whether this process only shows the crash screen, so the app's own setup is not needed in it. True in Android's
     * `:crash` process alone.
     */
    public val isCrashProcess: Boolean

    /**
     * Catches every crash from here on, so call it before any other setup. Whatever handled a crash before is still
     * called, such as a crash reporter. Calling it again replaces [app].
     *
     * On the desktop a crash is a throw that nothing caught, on any thread. The app's windows are hidden and a crash
     * window opens, and the process ends once the user is done with it: with 0 after Restart, otherwise with 1. An app
     * that Restart started waits here for the process it replaces, for five seconds at most.
     *
     * @return why nothing was installed: [CrashScreenError.NoFolder] where there is no folder to save a report in, or
     *   [CrashScreenError.Unsupported] where there is nothing to show a screen on, as in a web worker.
     */
    public fun install(app: CrashApp): EmptyResult<CrashScreenError>
}
