package com.fromwau.kern.crash.screen

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Bundle
import android.os.Process
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.viewinterop.AndroidView
import com.fromwau.kern.dirs.AppId
import com.fromwau.kern.result.assertSuccess
import java.io.File
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

/** What the processes of the test app tell the test, one line each. */
internal class Events(context: Context) {
    private val file = File(context.filesDir, "crash-test-events")

    fun add(line: String) = file.appendText("$line\n")

    fun all(): List<String> = if (file.exists()) file.readLines() else emptyList()

    fun clear() {
        val _ = file.delete()
    }

    fun starts(): List<Start> = all().mapNotNull(Start::fromOrNull)
}

/** One start of a process of the test app. */
internal data class Start(val process: String, val pid: Int, val isCrashProcess: Boolean, val oldOneLived: Boolean) {
    override fun toString(): String = "start $process $pid $isCrashProcess $oldOneLived"

    companion object {
        fun fromOrNull(line: String): Start? {
            val words = line.split(' ')
            if (words.size != 5 || words[0] != "start") return null
            return Start(words[1], words[2].toInt(), words[3].toBooleanStrict(), words[4].toBooleanStrict())
        }
    }
}

internal fun isAlive(pid: Int): Boolean = File("/proc/$pid").exists()

internal const val PREVIOUS_RAN = "previous handler ran"
internal const val HANDLER_KEPT = "install in the crash process kept the handler"

/** Written as the README tells an app to, but for what it notes for the test. */
class TestApp : Application() {
    override fun onCreate() {
        super.onCreate()
        val process = getProcessName().removePrefix(packageName)
        // The tests' own process, whose handler belongs to the test runner.
        if (process.isEmpty()) return

        val events = Events(this)
        val crashScreens = CrashScreens(this)
        val old = events.starts().lastOrNull { it.process == process }
        events.add(
            Start(process, Process.myPid(), crashScreens.isCrashProcess, old != null && isAlive(old.pid)).toString(),
        )
        val app = CrashApp(AppId("com", "fromwau", "kern"), ownPackage = packageName, name = "Test app")
        val before = Thread.getDefaultUncaughtExceptionHandler()
        if (crashScreens.isCrashProcess) {
            crashScreens.install(app).assertSuccess()
            if (Thread.getDefaultUncaughtExceptionHandler() === before) events.add(HANDLER_KEPT)
            return
        }

        Thread.setDefaultUncaughtExceptionHandler { crashed, thrown ->
            Thread.sleep(previousTakes.get())
            events.add(PREVIOUS_RAN)
            before!!.uncaughtException(crashed, thrown)
        }
        crashScreens.install(app).assertSuccess()
    }

    companion object {
        /** How long the handler that was there before takes, in milliseconds. */
        val previousTakes = AtomicLong()
    }
}

/** Shows [APP_TEXT] in a gate, and crashes as [CRASH] says once it is visible. */
class TestActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        TestApp.previousTakes.set(intent.getLongExtra(PREVIOUS_TAKES, 0))
        val content = ComposeView(this)
        content.setContent {
            CrashGate { AndroidView(factory = { TextView(it).apply { text = APP_TEXT } }) }
        }
        setContentView(content)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) return
        when (intent.getStringExtra(CRASH)) {
            ON_MAIN -> error("boom $ON_MAIN")
            ON_THREAD -> crashOnThread(CyclicBarrier(1))
            ON_TWO_THREADS -> {
                val together = CyclicBarrier(2)
                repeat(2) { crashOnThread(together) }
            }
        }
    }

    private fun crashOnThread(together: CyclicBarrier) {
        val _ = thread {
            val _ = together.await()
            error("boom $ON_THREAD")
        }
    }

    companion object {
        const val APP_TEXT = "the app"
        const val CRASH = "crash"
        const val PREVIOUS_TAKES = "previousTakes"
        const val ON_MAIN = "on main"
        const val ON_THREAD = "on a thread"
        const val ON_TWO_THREADS = "on two threads"
    }
}

class OtherActivity : Activity()
