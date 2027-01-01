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
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import kotlin.concurrent.thread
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

    /** Nowhere: a report of an earlier run waits for the gate. */
    Nowhere,
}

/** The handler [CrashingApp] has before the crash screen is installed. */
internal enum class Previous { Noting, Throwing, Stuck, None }

/** What [CrashingApp] does once the crash window shows. */
internal enum class Press {
    Quit,
    Restart,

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
    ;

    fun read(): String = checkNotNull(System.getenv(name)) { "$name is not set" }
}

internal const val CRASH_WINDOW = "echo stopped"

/** An app that crashes, and notes what it saw in a file, one fact a line after its process id. */
internal object CrashingApp {
    private val facts = File(Setting.KERN_TEST_FACTS.read())
    private val app = CrashApp(AppId("com", "fromwau", "echo"), ownPackage = "com.fromwau.echo")

    /** What fills the heap, held so that the heap stays full after the throw. */
    private val held = mutableListOf<ByteArray>()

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
        setPrevious(Previous.valueOf(Setting.KERN_TEST_PREVIOUS.read()))
        repeat(Setting.KERN_TEST_INSTALLS.read().toInt()) { CrashScreens().install(app).assertSuccess() }
        onWindowShown.set(::pressWhenShown)
        crash(ThrowIn.valueOf(Setting.KERN_TEST_THROW.read()))
    }

    private fun setPrevious(previous: Previous) {
        if (previous == Previous.None) return
        Thread.setDefaultUncaughtExceptionHandler { _, thrown ->
            note("previous ${thrown.message}")
            when (previous) {
                Previous.Throwing -> error("the previous handler threw")
                Previous.Stuck -> CountDownLatch(1).await()
                Previous.Noting, Previous.None -> Unit
            }
        }
    }

    private fun pressWhenShown(shown: ShownWindow) {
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
            // Long enough for a second window, or an end of the process, to show up.
            Thread.sleep(1_000)
            val titles = AwtWindow.getWindows().filter { it.isShowing }.map { it.title() }
            note("windows $titles")
            val saved = Installed.store?.load()
            note("saved ${saved?.type} ${saved?.message}")
            if (press == Press.Restart) checkNotNull(shown.restart) { "no Restart" }.invoke() else shown.close()
        }
    }

    private fun AwtWindow.title(): String? = when (this) {
        is java.awt.Frame -> title
        is java.awt.Dialog -> title
        else -> javaClass.name
    }

    private fun crash(where: ThrowIn) {
        when (where) {
            ThrowIn.Main -> error("boom")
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
            ThrowIn.Nowhere -> {
                check(Installed.store!!.save(app.reportOf(IllegalStateException("earlier"))))
                showApp(where)
            }
            ThrowIn.Composition, ThrowIn.LaterComposition, ThrowIn.Effect, ThrowIn.Launch -> showApp(where)
        }
    }

    private fun recurse(depth: Int): Int = recurse(depth + 1) + 1

    private fun showApp(where: ThrowIn) = application {
        CrashGate {
            Window(onCloseRequest = ::exitApplication, title = "echo") {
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
