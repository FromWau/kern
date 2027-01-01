@file:OptIn(ExperimentalAtomicApi::class, ExperimentalNativeApi::class)

package com.fromwau.kern.crash.screen

import com.fromwau.kern.dirs.BaseDirs
import com.fromwau.kern.dirs.current
import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.flatMap
import com.fromwau.kern.result.map
import com.fromwau.kern.result.mapError
import platform.posix.sleep
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.experimental.ExperimentalNativeApi
import kotlin.native.concurrent.ThreadLocal

public actual class CrashScreens {
    public actual val isCrashProcess: Boolean = false

    public actual fun install(app: CrashApp): EmptyResult<CrashScreenError> = BaseDirs.current()
        .mapError<_, _, CrashScreenError> { CrashScreenError.NoFolder(it) }
        .flatMap { dirs -> app.stateFolder(dirs) }
        .map { folder ->
            Installed.set(app, FileReportStore(folder))
            CrashHook.set()
        }
}

/** Records the first crash, lets the hook that was there before have it, and ends the process. */
private object CrashHook {
    private val isSet = AtomicBoolean(false)
    private val previous = AtomicReference<ReportUnhandledExceptionHook?>(null)
    private val hasCrashed = AtomicBoolean(false)

    /** Sets the hook once: a crash reporter's later hook may call this one, and setting it again would close a loop. */
    fun set() {
        if (isSet.compareAndSet(expectedValue = false, newValue = true)) {
            // Known before the hook is live, for a crash on another thread in between.
            previous.store(getUnhandledExceptionHook())
            previous.store(setUnhandledExceptionHook(::onCrash))
        }
    }

    private fun onCrash(thrown: Throwable) {
        // A coroutine of the previous hook threw: returning lets that hook finish, and the process ends after it.
        if (isHandlingCrash) return
        if (hasCrashed.compareAndSet(expectedValue = false, newValue = true)) {
            isHandlingCrash = true
            record(thrown)
            callPrevious(thrown)
        } else {
            // Ending the process now would cut off the thread that is saving the first crash, which ends it itself.
            sleep(FIRST_CRASH_SECONDS)
        }
        // A hook that returns would leave the app running after a throw in a coroutine.
        terminateWithUnhandledException(thrown)
    }

    private fun record(thrown: Throwable) {
        val app = Installed.app ?: return
        val store = Installed.store ?: return
        if (Installed.isShowingReport) {
            // The report may be what crashed, and would then stop every start.
            store.clear()
        } else {
            val _ = app.recordCrash(store, thrown)
        }
    }

    private fun callPrevious(thrown: Throwable) {
        try {
            previous.load()?.invoke(thrown)
        } catch (failure: Throwable) {
            // The process is to end with the crash itself, which then shows the hook's failure as well.
            thrown.addSuppressed(failure)
        }
    }
}

/** Whether this thread is the one in [CrashHook] with the first crash. */
@ThreadLocal
private var isHandlingCrash = false

/** More than the logger's flush, the save and a crash reporter's hook take together. */
private const val FIRST_CRASH_SECONDS = 10u
