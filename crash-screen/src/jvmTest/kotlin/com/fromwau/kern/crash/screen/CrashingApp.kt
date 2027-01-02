package com.fromwau.kern.crash.screen

import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import com.fromwau.kern.dirs.AppId
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.test.support.javaCommand
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.awt.AWTEvent
import java.awt.EventQueue
import java.awt.Toolkit
import java.awt.event.AWTEventListener
import java.awt.event.WindowEvent
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.swing.Timer
import kotlin.concurrent.thread
import kotlin.time.Clock
import kotlin.time.Instant
import kotlin.time.measureTime
import java.awt.Window as AwtWindow

/** Sleeps for the milliseconds it is given, as a process to wait for. */
internal object Sleeping {
    @JvmStatic
    fun main(args: Array<String>) = Thread.sleep(args[0].toLong())
}

internal fun sleepCommand(millis: String): List<String> = javaCommand(Sleeping::class, millis)

/** Where [CrashingApp] throws. */
internal enum class ThrowIn {
    Main,
    Composition,
    LaterComposition,
    Effect,
    Launch,
    DaemonThread,
    TwoThreads,
    FullStack,
    FullHeap,

    /** On the UI thread, again and again, as a timer of the app's that stays broken. */
    Timer,

    /** With an exception whose message never comes, so that no full report can be built. */
    StuckMessage,

    /** On a thread of its own, while the app is slow to open its first window. */
    SlowStart,

    /** In the window of a saved report, on a heap with no room for a single object. Opens no window. */
    SavedReportOnFullHeap,

    /** Nowhere: a report of an earlier run waits for the gate. */
    Nowhere,
}

/** The handler [CrashingApp] has before the crash screen is installed. */
internal enum class Previous {
    Noting,
    Throwing,
    Stuck,
    None,

    /** Throws like [Throwing], but set after the crash screen was installed, without calling that one. */
    ThrowingInFront,
}

/** When the disk of [CrashingApp] takes the report of its crash. */
internal enum class Save {
    AtOnce,

    /** Later than the crash handler waits before it goes on. */
    Late,

    /** Once the process is ending, which then waits for it for a moment. */
    WhileEnding,
    Never,
}

/** What [CrashingApp] does once the crash window shows. */
internal enum class Press {
    Quit,
    Restart,

    /** Presses Restart after the file with the arguments of `java` was deleted. */
    RestartWithoutArgumentFile,

    /** Closes every window of the process, as an app's own code may. */
    DisposeWindows,

    /** Throws in the window itself. */
    Throw,

    /** Throws on a thread of the app's, with the window open. */
    ThrowOnThread,
}

/** The environment variables that tell [CrashingApp] what to do. */
internal enum class Setting {
    KERN_TEST_FACTS,
    KERN_TEST_THROW,
    KERN_TEST_PREVIOUS,
    KERN_TEST_PRESS,
    KERN_TEST_INSTALLS,
    KERN_TEST_SAVE,
    ;

    fun read(): String = checkNotNull(System.getenv(name)) { "$name is not set" }
}

internal const val CRASH_WINDOW = "echo stopped"
private const val APP_WINDOW = "echo"

/** Before the milliseconds the UI thread took for [UI_EVENTS] events. */
internal const val ANSWERED = "UI thread answered in "
private const val UI_EVENTS = 10

/** The file beside the facts that `java` may have its arguments from. */
internal const val ARGUMENT_FILE = "arguments.txt"

/** Before whether a save [Save.WhileEnding] kept the report. */
internal const val LATE_SAVE = "late save "

/** Before when the report in the window says the app crashed, and [CrashingApp.timeBefore] or else the saved time. */
internal const val TIMES = "times "

/** An app that crashes, and notes what it saw in a file, one fact a line after its process id. */
internal object CrashingApp {
    private val facts = File(Setting.KERN_TEST_FACTS.read())
    private val app = CrashApp(AppId("com", "fromwau", "echo"), ownPackage = "com.fromwau.echo")

    /** What fills the heap, held so that the heap stays full from the throw until the crash window shows. */
    private val held = mutableListOf<ByteArray>()

    /** Fills the heap to the last bytes, each array holding the one before. */
    private var chain: Array<Any?>? = null

    /** The time of the report the slow store was given, or when the message that never comes was first read. */
    private val timeBefore = AtomicReference<Instant?>()

    private val isCrashWindowShown = CountDownLatch(1)
    private val isAppWindowOpened = CountDownLatch(1)

    @Synchronized
    private fun note(fact: String) = facts.appendText("${ProcessHandle.current().pid()} $fact\n")

    @JvmStatic
    fun main(args: Array<String>) {
        note("start")
        val replaced = System.getenv(REPLACES_VARIABLE)
        if (replaced != null) {
            CrashScreens().install(app).assertSuccess()
            val pid = replaced.substringBefore(':').toLong()
            note("second run, first alive ${ProcessHandle.of(pid).isPresent}, arguments ${args.toList()}")
            return
        }
        val previous = Previous.valueOf(Setting.KERN_TEST_PREVIOUS.read())
        if (previous != Previous.ThrowingInFront) setPrevious(previous)
        repeat(Setting.KERN_TEST_INSTALLS.read().toInt()) { CrashScreens().install(app).assertSuccess() }
        if (previous == Previous.ThrowingInFront) setPrevious(previous)
        slowDown(Save.valueOf(Setting.KERN_TEST_SAVE.read()))
        onWindowShown.set(::pressWhenShown)
        crash(ThrowIn.valueOf(Setting.KERN_TEST_THROW.read()))
    }

    private fun slowDown(save: Save) {
        val store = checkNotNull(Installed.store)
        val isEnding = CountDownLatch(1)
        val isLateSaveOver = CountDownLatch(1)
        val saveWhenTold = { report: CrashReport ->
            when (save) {
                Save.AtOnce -> store.save(report)
                Save.Late -> {
                    Thread.sleep(6_000)
                    store.save(report)
                }
                Save.WhileEnding -> {
                    isEnding.await()
                    val isSaved = store.save(report)
                    note("$LATE_SAVE$isSaved")
                    isLateSaveOver.countDown()
                    isSaved
                }
                Save.Never -> {
                    CountDownLatch(1).await()
                    false
                }
            }
        }
        if (save == Save.WhileEnding) {
            Runtime.getRuntime().addShutdownHook(
                Thread {
                    isEnding.countDown()
                    val _ = isLateSaveOver.await(3, TimeUnit.SECONDS)
                },
            )
        }
        if (save != Save.AtOnce) Installed.set(app, SlowStore(store, saveWhenTold))
    }

    private class SlowStore(
        store: ReportStore,
        private val onSave: (CrashReport) -> Boolean,
    ) : ReportStore by store {
        override fun save(report: CrashReport): Boolean {
            timeBefore.set(report.crashedAt)
            return onSave(report)
        }
    }

    private class StuckMessageException : Exception() {
        override val message: String?
            get() {
                val _ = timeBefore.compareAndSet(null, Clock.System.now())
                CountDownLatch(1).await()
                return null
            }
    }

    private fun setPrevious(previous: Previous) {
        if (previous == Previous.None) return
        Thread.setDefaultUncaughtExceptionHandler { _, thrown ->
            note("previous ${thrown.message}")
            when (previous) {
                Previous.Throwing, Previous.ThrowingInFront -> error("the previous handler threw")
                Previous.Stuck -> CountDownLatch(1).await()
                Previous.Noting, Previous.None -> Unit
            }
        }
    }

    private fun pressWhenShown(shown: ShownWindow) {
        // First, as all below needs memory, and without it nobody presses Quit.
        held.clear()
        isCrashWindowShown.countDown()
        val press = Press.valueOf(Setting.KERN_TEST_PRESS.read())
        if (press == Press.Throw) {
            note("window about to throw")
            error("the crash window threw")
        }
        if (press == Press.ThrowOnThread) {
            note("window shown")
            thread { error("elsewhere") }
            return
        }
        thread(isDaemon = true) {
            try {
                noteAndPress(press, shown)
            } catch (failed: Throwable) {
                // Nobody else closes the window, so the run would last until the test's limit.
                shown.close()
                throw failed
            }
        }
    }

    private fun noteAndPress(
        press: Press,
        shown: ShownWindow,
    ) {
        when (ThrowIn.valueOf(Setting.KERN_TEST_THROW.read())) {
            ThrowIn.SlowStart -> showAppWindowAgain()
            ThrowIn.Timer -> noteAnswers()
            else -> Unit
        }
        // Long enough for a second window, or an end of the process, to show up.
        Thread.sleep(1_000)
        val titles = AwtWindow.getWindows().filter { it.isShowing }.map { it.title() }
        note("windows $titles")
        val saved = Installed.store?.load()
        note("saved ${saved?.type} ${saved?.message}")
        note("$TIMES${shown.report.crashedAt} ${timeBefore.get() ?: saved?.crashedAt}")
        when (press) {
            Press.Restart -> checkNotNull(shown.restart) { "no Restart" }.invoke()
            Press.RestartWithoutArgumentFile -> {
                check(File(facts.parentFile, ARGUMENT_FILE).delete())
                checkNotNull(shown.restart) { "no Restart" }.invoke()
            }
            Press.DisposeWindows -> EventQueue.invokeAndWait { AwtWindow.getWindows().forEach { it.dispose() } }
            else -> shown.close()
        }
    }

    /** Waits for the app's window to open, which the system reports for one that was hidden at once too. */
    private fun noteAppWindowOpened() {
        val onOpened = AWTEventListener { event ->
            if (event.id == WindowEvent.WINDOW_OPENED && (event.source as AwtWindow).title() == APP_WINDOW) {
                note("app window opened")
                isAppWindowOpened.countDown()
            }
        }
        Toolkit.getDefaultToolkit().addAWTEventListener(onOpened, AWTEvent.WINDOW_EVENT_MASK)
    }

    /** Shows the app's window a second time once it was opened. */
    private fun showAppWindowAgain() {
        isAppWindowOpened.await()
        Thread.sleep(1_000)
        EventQueue.invokeAndWait {
            val window = AwtWindow.getWindows().single { it.title() == APP_WINDOW }
            val wasShowing = window.isShowing
            window.isVisible = true
            note("app window showing $wasShowing, again ${window.isShowing}")
        }
    }

    /** Notes how long the UI thread takes for as many events, one after the other, as a few clicks are. */
    private fun noteAnswers() {
        val took = measureTime { repeat(UI_EVENTS) { EventQueue.invokeAndWait {} } }
        note("$ANSWERED${took.inWholeMilliseconds}")
    }

    private fun AwtWindow.title(): String? = when (this) {
        is java.awt.Frame -> title
        is java.awt.Dialog -> title
        else -> javaClass.name
    }

    private fun crash(where: ThrowIn) {
        when (where) {
            ThrowIn.Main -> error("boom")
            ThrowIn.StuckMessage -> throw StuckMessageException()
            ThrowIn.DaemonThread -> thread(isDaemon = true) { error("boom") }.join()
            ThrowIn.TwoThreads -> {
                val both = CyclicBarrier(2)
                listOf("one", "two").map {
                    thread {
                        val _ = both.await()
                        error(it)
                    }
                }.forEach { it.join() }
            }
            ThrowIn.FullStack -> thread { println(recurse(0)) }.join()
            ThrowIn.FullHeap -> thread { while (true) held += ByteArray(1 shl 20) }.join()
            ThrowIn.Timer -> {
                val timer = Timer(100) { error("tick") }
                // A coalescing timer forgets its last event only where that did not throw, so it would tick just once.
                timer.isCoalesce = false
                timer.start()
                // Swing's timer thread is a daemon, so the process would end before the first tick.
                isCrashWindowShown.await()
            }
            ThrowIn.SlowStart -> {
                noteAppWindowOpened()
                val _ = thread { error("boom") }
                isCrashWindowShown.await()
                // Without the gate, which would show the crash that was just saved and not the app.
                application { Window(onCloseRequest = ::exitApplication, title = APP_WINDOW) { BasicText("echo") } }
            }
            ThrowIn.SavedReportOnFullHeap -> {
                check(Installed.store!!.save(app.reportOf(IllegalStateException("earlier"))))
                val thrown = IllegalStateException("the saved report threw")
                fillHeap(arrayLength = 1 shl 17)
                fillHeap(arrayLength = 1 shl 7)
                fillHeap(arrayLength = 1)
                // Called here, as on such a heap Compose may fail before it hands on what its window threw.
                endAfterSavedReportFailed(thrown)
            }
            ThrowIn.Nowhere -> {
                check(Installed.store!!.save(app.reportOf(IllegalStateException("earlier"))))
                showApp(where)
            }
            ThrowIn.Composition, ThrowIn.LaterComposition, ThrowIn.Effect, ThrowIn.Launch -> showApp(where)
        }
    }

    private fun fillHeap(arrayLength: Int) {
        try {
            while (true) {
                val next = arrayOfNulls<Any>(arrayLength)
                next[0] = chain
                chain = next
            }
        } catch (_: OutOfMemoryError) {
            // Full for this length.
        }
    }

    private fun recurse(depth: Int): Int = recurse(depth + 1) + 1

    private fun showApp(where: ThrowIn) = application {
        CrashGate {
            Window(onCloseRequest = ::exitApplication, title = APP_WINDOW) {
                Content(where, ::exitApplication)
            }
        }
    }

    @Composable
    private fun Content(
        where: ThrowIn,
        exit: () -> Unit,
    ) {
        BasicText("echo")
        // Read while composing: a throw in here is the app's crash, not one of the report shown before.
        val isStillReport = remember { Installed.isShowingReport }
        when (where) {
            ThrowIn.Composition -> error("boom")
            ThrowIn.LaterComposition -> {
                var isBroken by remember { mutableStateOf(false) }
                LaunchedEffect(Unit) {
                    delay(300)
                    isBroken = true
                }
                if (isBroken) error("boom")
            }
            ThrowIn.Effect -> LaunchedEffect(Unit) {
                delay(300)
                error("boom")
            }
            ThrowIn.Launch -> {
                val scope = rememberCoroutineScope()
                LaunchedEffect(Unit) {
                    delay(300)
                    val _ = scope.launch { error("boom") }
                }
            }
            else -> LaunchedEffect(Unit) {
                note("app shown, saved ${Installed.store?.load()?.message}, report showing $isStillReport")
                exit()
            }
        }
    }
}
