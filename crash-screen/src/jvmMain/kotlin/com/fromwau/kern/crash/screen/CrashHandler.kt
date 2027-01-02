package com.fromwau.kern.crash.screen

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** For building a report once more, where saving the first one never ended. */
private val BUILD_LIMIT = 1.seconds

/** For the logger's flush, which takes a second at most, and a disk that may not answer. */
private val RECORD_LIMIT = 4.seconds

/** What a save still going gets on top before the process ends without the user's choice. Nobody waits for that end. */
private val LATE_SAVE_LIMIT = 10.seconds

/** How long the crash window waits for the handler before this one, which goes on behind it. */
private val PREVIOUS_LIMIT = 2.seconds
private val CLEAR_LIMIT = 2.seconds

/** How many later throws the handler before this one may hold at a time, each on a thread it may never let go. */
private const val MOST_PASSED_ON = 16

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
 * 4. start the app again where the user wants that, delete the report and end the process.
 *
 * Without a window, or where the app does not start, the report stays for the next start, and a save that took longer
 * than step 1 waits gets more time before the process ends. Every later throw just goes to [previous], and its thread
 * does not wait: it may be the UI thread, which the crash window needs. A crash while [CrashGate] shows a saved report
 * only gets step 2, see [endWithoutReport].
 */
internal class CrashHandler private constructor(
    private val previous: Thread.UncaughtExceptionHandler?,
) : Thread.UncaughtExceptionHandler {
    private val firstHandling = AtomicReference<Handling?>(Handling())

    // Nothing is claimed on this thread, whose stack may be full: a throw from here is a crash still unclaimed.
    // Nullable, as Kotlin checks other parameters first, and that check's text needs memory a full heap may not have.
    override fun uncaughtException(
        thread: Thread?,
        thrown: Throwable?,
    ) {
        freeReserve()
        if (thread == null || thrown == null) return
        if (Thread.currentThread() is CrashThread) {
            // A handler in front of this one passes on a throw that is already being handled, with a time limit for
            // both. Returning before [previous] did could end the process under it.
            passOn(previous, thread, thrown)
            return
        }
        val handling = firstHandling.getAndSet(null) ?: Handling()
        handling.start(thread, thrown)
    }

    /** The handling of one throw. The first is made ahead of the crash, when there may be no memory left to make it. */
    private inner class Handling {
        private lateinit var thread: Thread
        private lateinit var thrown: Throwable
        private val isDealtWith = CountDownLatch(1)
        private val isSaveSettled = CountDownLatch(1)
        private val work = { handle(thread, thrown, isDealtWith, isSaveSettled) }
        private val worker = newCrashThread(work)

        fun start(
            thread: Thread,
            thrown: Throwable,
        ) {
            this.thread = thread
            this.thrown = thrown
            worker.startOr(work)
            isDealtWith.awaitAtMost(RECORD_LIMIT + BUILD_LIMIT)
        }
    }

    private fun handle(
        thread: Thread,
        thrown: Throwable,
        isDealtWith: CountDownLatch,
        isSaveSettled: CountDownLatch,
    ) {
        if (!claim()) {
            isDealtWith.countDown()
            passOnLater(thread, thrown)
            return
        }
        if (Installed.isShowingReport) {
            isDealtWith.countDown()
            endWithoutReport { passOn(previous, thread, thrown) }
            return
        }
        val status = try {
            val report = record(thrown, isSaveSettled)
            isDealtWith.countDown()
            val _ = within(PREVIOUS_LIMIT) { passOn(previous, thread, thrown) }
            report?.let { showAndAct(it, isSaveSettled) } ?: FAILED
        } catch (_: Throwable) {
            FAILED
        } finally {
            isDealtWith.countDown()
        }
        try {
            isSaveSettled.awaitAtMost(LATE_SAVE_LIMIT)
        } catch (_: Throwable) {
            // Out of memory even to wait, and the process is to end all the same.
        }
        endProcess(status)
    }

    /** Saves the report and returns it. [isSaveSettled] is counted down once the save is over, which may be later. */
    private fun record(
        thrown: Throwable,
        isSaveSettled: CountDownLatch,
    ): CrashReport? {
        val app = Installed.app
        val store = Installed.store
        if (app == null || store == null) {
            isSaveSettled.countDown()
            return null
        }
        val crashedAt = nowOrNull()
        val built = AtomicReference<CrashReport?>()
        val save = {
            try {
                built.set(app.recordCrash(store, thrown, crashedAt).report)
            } finally {
                isSaveSettled.countDown()
            }
        }
        if (!within(RECORD_LIMIT, save)) {
            // The disk or a sink never answered, and the window can show the report all the same.
            val _ = within(BUILD_LIMIT) { built.set(app.reportOf(thrown, crashedAt)) }
        }
        val name = thrown.javaClass.name
        return built.get()
            ?: app.reportOf(type = name, message = null, where = null, crashedAt = crashedAt, trace = name)
    }

    /** Passes on a throw after the crash, or just prints it where [previous] holds on to too many already. */
    private fun passOnLater(
        thread: Thread,
        thrown: Throwable,
    ) {
        if (!passedOn.tryAcquire()) {
            printAsTheJvmDoes(thread, thrown)
            return
        }
        try {
            passOn(previous, thread, thrown)
        } finally {
            passedOn.release()
        }
    }

    companion object {
        /** Whether the crash of this process has happened, for every handler in the chain. */
        private val isCrashed = AtomicBoolean()

        private val passedOn = Semaphore(MOST_PASSED_ON)

        /** Let go at the first throw, so that a full heap has room to save the report. */
        private val reserve = AtomicReference<ByteArray?>(ByteArray(RESERVED_BYTES))

        fun freeReserve() = reserve.set(null)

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
 * Ends the process after a crash while a saved report was showing. That report is deleted and none is saved: drawing it
 * may be what threw, and then no start would ever get to the app.
 */
private fun endWithoutReport(passOn: () -> Unit) {
    try {
        val _ = within(CLEAR_LIMIT) { Installed.store?.clear() }
        val _ = within(PREVIOUS_LIMIT, passOn)
    } catch (_: Throwable) {
        // Out of memory even for a step. The crash is claimed, so nothing else would end the process.
    }
    endProcess(FAILED)
}

private fun newCrashThread(work: () -> Unit): Thread = newThread("kern crash", keepsProcess = true, work)

/** Starts this thread, or runs [work] in place where there is no memory for a thread. */
private fun Thread.startOr(work: () -> Unit) {
    try {
        start()
    } catch (_: OutOfMemoryError) {
        work()
    }
}

/** Ends the process after the window of a saved report threw [thrown], as [CrashHandler] does for any other thread. */
internal fun endAfterSavedReportFailed(thrown: Throwable?) {
    // Before anything that needs memory, and [thrown] is nullable for the same reason as in [CrashHandler].
    CrashHandler.freeReserve()
    if (thrown == null) return
    val thread = Thread.currentThread()
    val passOn = { passOn(Thread.getDefaultUncaughtExceptionHandler(), thread, thrown) }
    val work = { if (CrashHandler.claim()) endWithoutReport(passOn) }
    newCrashThread(work).startOr(work)
}

/**
 * Shows [report] and does what the user chose there. Where that deletes the report, a save still going is not wanted
 * any more, which counts [isSaveSettled] down. Returns the status to end the process with.
 */
private fun showAndAct(
    report: CrashReport,
    isSaveSettled: CountDownLatch,
): Int {
    val command = ownCommand()
    val choice = showCrashWindow(report, canRestart = command != null)
    val isRestarted = choice == CrashChoice.Restart && command != null && startAgain(command)
    if (isRestarted || choice == CrashChoice.Quit) {
        val _ = within(CLEAR_LIMIT) { Installed.store?.clearForGood() }
        isSaveSettled.countDown()
    }
    return if (isRestarted) RESTARTED else FAILED
}

/** Calls [handler], or prints the trace as the JVM does where there is none or it throws itself. */
private fun passOn(
    handler: Thread.UncaughtExceptionHandler?,
    thread: Thread,
    thrown: Throwable,
) {
    if (handler == null) {
        printAsTheJvmDoes(thread, thrown)
        return
    }
    try {
        handler.uncaughtException(thread, thrown)
    } catch (failed: Throwable) {
        printAsTheJvmDoes(thread, thrown)
        printAsTheJvmDoes(Thread.currentThread(), failed)
    }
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
