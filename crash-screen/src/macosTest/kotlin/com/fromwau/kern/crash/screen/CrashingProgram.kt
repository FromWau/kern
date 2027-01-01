@file:OptIn(ExperimentalForeignApi::class, ExperimentalNativeApi::class)

package com.fromwau.kern.crash.screen

import com.fromwau.kern.dirs.AppId
import com.fromwau.kern.result.assertSuccess
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.convert
import kotlinx.cinterop.toKString
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import platform.darwin.DISPATCH_QUEUE_PRIORITY_DEFAULT
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_global_queue
import platform.posix.getenv
import platform.posix.sleep
import kotlin.experimental.ExperimentalNativeApi
import kotlin.test.Test

/** Names the [Crash] a run of this test binary is to end by. */
internal const val CRASH = "KERN_CRASH_SCREEN_CRASH"

/** The application part of the [AppId] such a run installs with, which names the folder of its report. */
internal const val CRASHING_APP = "KERN_CRASH_SCREEN_APP"

/** What the hook set before kern's prints, followed by the message of the crash. */
internal const val PREVIOUS_HOOK = "the previous hook saw "

/** The message of what the previous hook throws for [Crash.PreviousHookThrows]. */
internal const val PREVIOUS_HOOK_FAILURE = "the previous hook failed"

/** What a hook set after kern's prints, followed by the message of the crash. */
internal const val LATER_HOOK = "the later hook saw "

/** What a coroutine prints before it throws. */
internal const val ABOUT_TO_THROW = "a coroutine is about to throw"

/** How a run of this test binary crashes. */
internal enum class Crash {
    PlainThrow,
    ThrowInLaunch,
    TwoThreads,
    PreviousHookThrows,
    PreviousHookLaunchesThrow,
    PreviousHookEndsProcess,
    InstalledTwice,
    LaterHook,
    WhileReportShows,
}

internal fun appIdOf(application: String): AppId = AppId("com", "fromwau", application)

/** Crashes in a process of its own, for [CrashHookMacosTest]. */
class CrashingProgram {
    @Test
    fun `crashes where it is asked to`() {
        val crash = Crash.valueOf(getenv(CRASH)?.toKString() ?: return)
        val app = appIdOf(getenv(CRASHING_APP)?.toKString() ?: error("no $CRASHING_APP"))

        setUnhandledExceptionHook { thrown ->
            when (crash) {
                // Long enough for the second thread to end the process first, were it let go.
                Crash.TwoThreads -> sleep(1u)
                Crash.PreviousHookLaunchesThrow -> throwInLaunch("nested", Dispatchers.Unconfined)
                else -> {}
            }
            println(PREVIOUS_HOOK + thrown.message)
            when (crash) {
                Crash.PreviousHookThrows -> error(PREVIOUS_HOOK_FAILURE)
                Crash.PreviousHookEndsProcess -> terminateWithUnhandledException(thrown)
                else -> {}
            }
        }
        install(app, name = "first")

        when (crash) {
            Crash.PlainThrow,
            Crash.PreviousHookThrows,
            Crash.PreviousHookLaunchesThrow,
            Crash.PreviousHookEndsProcess,
            -> throwPlainly()
            Crash.ThrowInLaunch -> throwInLaunch("launched")
            Crash.TwoThreads -> {
                throwInLaunch("one")
                throwInLaunch("two")
            }
            Crash.InstalledTwice -> {
                install(app, name = "second")
                throwPlainly()
            }
            Crash.LaterHook -> {
                setLaterHook()
                throwPlainly()
            }
            Crash.WhileReportShows -> {
                check(Installed.store?.save(someReport()) == true) { "no report to show" }
                Installed.isShowingReport = true
                throwPlainly()
            }
        }
        // Reached only where a crash did not end the process, which then exits with 0.
        sleep(10u)
    }

    private fun install(
        id: AppId,
        name: String,
    ) {
        CrashScreens()
            .install(CrashApp(id, ownPackage = "com.fromwau.kern.crash.screen", name = name))
            .assertSuccess()
    }

    // On a thread of the system's: from this one the throw would pass native code back to the test runner's catch.
    private fun throwPlainly() {
        dispatch_async(dispatch_get_global_queue(DISPATCH_QUEUE_PRIORITY_DEFAULT.convert(), 0u)) { error("plain") }
    }

    private fun throwInLaunch(
        message: String,
        dispatcher: CoroutineDispatcher = Dispatchers.Default,
    ) {
        val _ = CoroutineScope(dispatcher).launch {
            println(ABOUT_TO_THROW)
            error(message)
        }
    }

    // As NSExceptionKt sets the hook of Crashlytics, and Sentry its own.
    private fun setLaterHook() {
        var below: ReportUnhandledExceptionHook? = null
        below = setUnhandledExceptionHook { thrown ->
            println(LATER_HOOK + thrown.message)
            below?.invoke(thrown)
            terminateWithUnhandledException(thrown)
        }
    }
}
