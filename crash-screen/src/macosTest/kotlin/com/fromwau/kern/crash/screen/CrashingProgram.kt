@file:OptIn(ExperimentalForeignApi::class, ExperimentalNativeApi::class)

package com.fromwau.kern.crash.screen

import com.fromwau.kern.dirs.AppId
import com.fromwau.kern.result.assertSuccess
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.toKString
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import platform.Foundation.NSBlockOperation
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
    InstalledTwice,
    LaterHook,
}

internal fun appIdOf(application: String): AppId = AppId("com", "fromwau", application)

/** Crashes in a process of its own, for [CrashHookMacosTest]. */
class CrashingProgram {
    @Test
    fun `crashes where it is asked to`() {
        val crash = Crash.valueOf(getenv(CRASH)?.toKString() ?: return)
        val app = appIdOf(getenv(CRASHING_APP)?.toKString() ?: error("no $CRASHING_APP"))

        setUnhandledExceptionHook { thrown ->
            // Long enough for the second thread to end the process first, were it let go.
            if (crash == Crash.TwoThreads) sleep(1u)
            println(PREVIOUS_HOOK + thrown.message)
            if (crash == Crash.PreviousHookThrows) error("the previous hook failed")
        }
        install(app, name = "first")

        when (crash) {
            Crash.PlainThrow, Crash.PreviousHookThrows -> throwPlainly()
            Crash.ThrowInLaunch -> throwInLaunch("launched")
            Crash.TwoThreads -> {
                throwInLaunch("one of two")
                throwInLaunch("one of two")
            }
            Crash.InstalledTwice -> {
                install(app, name = "second")
                throwPlainly()
            }
            Crash.LaterHook -> {
                setLaterHook()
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

    // The test runner catches what a test throws, but nothing can catch what a block throws into Foundation.
    private fun throwPlainly() {
        NSBlockOperation.blockOperationWithBlock { error("plain") }.start()
    }

    private fun throwInLaunch(message: String) {
        val _ = CoroutineScope(Dispatchers.Default).launch {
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
