package com.fromwau.kern.crash.screen

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** For the logger's flush, which takes a second at most, and a disk that may not answer. */
private val RECORD_LIMIT = 4.seconds

/** How long the crash window waits for the handler before this one, which goes on behind it. */
private val PREVIOUS_LIMIT = 2.seconds
private val CLEAR_LIMIT = 2.seconds

private const val RESERVED_BYTES = 2 * 1024 * 1024

private const val RESTARTED = 0
private const val FAILED = 1

/**
 * Handles what no thread caught. The first throw in the process is the crash, in this order, each step with a time
 * limit so that none can keep the next one away:
 *
 * 1. flush the logger, build the report and save it, while the thread that threw waits;
 * 2. call [previous], or print the trace as the JVM does where there is none;
 * 3. hide the app's windows and show the crash window until the user is done with it;
 * 4. delete the report, start the app again where the user wants that, and end the process.
 *
 * Without a window, step 4 only ends the process, and the report waits for the next start. Every later throw just goes
 * to [previous].
 */
internal class CrashHandler private constructor(
    private val previous: Thread.UncaughtExceptionHandler?,
) : Thread.UncaughtExceptionHandler {
    override fun uncaughtException(
        thread: Thread,
        thrown: Throwable,
    ) {
        reserve.set(null)
        val isDealtWith = CountDownLatch(1)
        val work = { handle(thread, thrown, isDealtWith) }
        // Nothing is claimed on this thread, whose stack may be full: a throw from here is a crash still unclaimed.
        try {
            newThread("kern crash", keepsProcess = true, work).start()
        } catch (_: OutOfMemoryError) {
            work()
        }
        isDealtWith.awaitAtMost(RECORD_LIMIT + 1.seconds)
    }

    private fun handle(
        thread: Thread,
        thrown: Throwable,
        isDealtWith: CountDownLatch,
    ) {
        if (!claim()) {
            val _ = within(PREVIOUS_LIMIT) { passOn(thread, thrown) }
            isDealtWith.countDown()
            return
        }
        val status = try {
            val report = record(thrown)
            isDealtWith.countDown()
            val _ = within(PREVIOUS_LIMIT) { passOn(thread, thrown) }
            report?.let(::showAndAct) ?: FAILED
        } catch (_: Throwable) {
            FAILED
        } finally {
            isDealtWith.countDown()
        }
        endProcess(status)
    }

    private fun record(thrown: Throwable): CrashReport? {
        val app = Installed.app ?: return null
        val store = Installed.store ?: return null
        val built = AtomicReference<CrashReport?>()
        val _ = within(RECORD_LIMIT) {
            // Kept before the save, so a disk that never answers does not take the report from the window.
            val crash = recordCrash(store) { app.reportOf(thrown).also(built::set) }
            built.set(crash.report)
        }
        val name = thrown.javaClass.name
        return built.get() ?: app.reportOf(type = name, message = null, where = null, trace = name)
    }

    private fun passOn(
        thread: Thread,
        thrown: Throwable,
    ) {
        if (previous == null) {
            printAsTheJvmDoes(thread, thrown)
            return
        }
        try {
            previous.uncaughtException(thread, thrown)
        } catch (failed: Throwable) {
            printAsTheJvmDoes(thread, thrown)
            printAsTheJvmDoes(Thread.currentThread(), failed)
        }
    }

    companion object {
        /** Whether the crash of this process has happened, for every handler in the chain. */
        private val isCrashed = AtomicBoolean()

        /** Let go at the first throw, so that a full heap has room to save the report. */
        private val reserve = AtomicReference<ByteArray?>(ByteArray(RESERVED_BYTES))

        /**
         * Puts a handler in front of the current one, unless that is one already. Where another library's handler came
         * in between, the older one stays behind it and only passes on, since the crash is claimed by then.
         */
        fun putInFront() {
            val current = Thread.getDefaultUncaughtExceptionHandler()
            if (current !is CrashHandler) Thread.setDefaultUncaughtExceptionHandler(CrashHandler(current))
        }

        /** Claims the crash of this process for a caller that then ends the process; false where it is claimed. */
        fun claim(): Boolean = isCrashed.compareAndSet(false, true)
    }
}

/**
 * Ends the process after the screen of a saved report threw [thrown]. That report is deleted, as the next start would
 * throw on it again and never get to the app.
 */
internal fun endAfterSavedReportFailed(thrown: Throwable) {
    if (!CrashHandler.claim()) return
    val thread = Thread.currentThread()
    newThread("kern crash", keepsProcess = true) {
        val _ = within(CLEAR_LIMIT) { Installed.store?.clear() }
        val _ = within(PREVIOUS_LIMIT) {
            val handler = Thread.getDefaultUncaughtExceptionHandler()
            if (handler == null) printAsTheJvmDoes(thread, thrown) else handler.uncaughtException(thread, thrown)
        }
        endProcess(FAILED)
    }.start()
}

/** Shows [report] and does what the user chose there. Returns the status to end the process with. */
private fun showAndAct(report: CrashReport): Int {
    val command = ownCommand()
    val choice = showCrashWindow(report, canRestart = command != null)
    if (choice != CrashChoice.NoWindow) {
        val _ = within(CLEAR_LIMIT) { Installed.store?.clear() }
    }
    val isRestarted = choice == CrashChoice.Restart && command != null && startAgain(command)
    return if (isRestarted) RESTARTED else FAILED
}

private fun printAsTheJvmDoes(
    thread: Thread,
    thrown: Throwable,
) {
    System.err.print("Exception in thread \"${thread.name}\" ")
    thrown.printStackTrace()
}

private fun CountDownLatch.awaitAtMost(limit: Duration) {
    try {
        val _ = await(limit.inWholeMilliseconds, TimeUnit.MILLISECONDS)
    } catch (_: InterruptedException) {
        Thread.currentThread().interrupt()
    }
}
