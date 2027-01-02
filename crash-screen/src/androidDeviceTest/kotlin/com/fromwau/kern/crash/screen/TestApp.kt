package com.fromwau.kern.crash.screen

import android.app.Activity
import android.app.Application
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Process
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.viewinterop.AndroidView
import com.fromwau.kern.dirs.AppId
import com.fromwau.kern.result.assertSuccess
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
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

/** Asked by signal 0, as /proc hides a process of a release app even from the app's other processes. */
internal fun isAlive(pid: Int): Boolean = try {
    Os.kill(pid, 0)
    true
} catch (_: ErrnoException) {
    false
}

internal const val APP = ":app"
internal const val CRASH = ":crash"
internal const val OTHER = ":other"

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

        // Android does the same to every process of a release app, and a test app is never one.
        val _ = Os.prctl(OsConstants.PR_SET_DUMPABLE, 0, 0, 0, 0)
        Thread.setDefaultUncaughtExceptionHandler { crashed, thrown ->
            Thread.sleep(previousTakes.get())
            events.add(PREVIOUS_RAN)
            if (previousThrows.get()) error("the previous handler failed")
            before!!.uncaughtException(crashed, thrown)
        }
        if (process == APP) {
            // The package's real main process is the tests' own.
            crashScreens.install(app, mainProcess = packageName + APP).assertSuccess()
        } else {
            crashScreens.install(app).assertSuccess()
        }
    }

    companion object {
        /** How long the handler that was there before takes, in milliseconds. */
        val previousTakes = AtomicLong()

        /** Whether that handler throws instead of ending the process. */
        val previousThrows = AtomicBoolean()
    }
}

/** Shows [APP_TEXT] in a gate, and crashes as [CRASH] says once it is visible. */
class TestActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        TestApp.previousTakes.set(intent.getLongExtra(PREVIOUS_TAKES, 0))
        TestApp.previousThrows.set(intent.getBooleanExtra(PREVIOUS_THROWS, false))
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
            ON_FULL_HEAP -> {
                FullHeap.fillBeforeTheHandler()
                // Once Android's calls that follow the start are over: one that runs out of memory ends the process.
                val _ = Handler(mainLooper).postDelayed({ error("boom $ON_FULL_HEAP") }, 1_000)
            }
            ON_TWO_THREADS -> {
                val together = CyclicBarrier(2)
                repeat(2) { crashOnThread(together) }
            }
            IN_OTHER_PROCESS -> {
                val _ = startService(Intent(this, TestService::class.java))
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
        const val PREVIOUS_THROWS = "previousThrows"
        const val ON_MAIN = "on main"
        const val ON_THREAD = "on a thread"
        const val ON_FULL_HEAP = "on a full heap"
        const val ON_TWO_THREADS = "on two threads"
        const val IN_OTHER_PROCESS = "in another process"
    }
}

/** Fills the heap of this process for good, down to the last few bytes, right before kern's handler is called. */
private object FullHeap {
    private class Link(val bytes: ByteArray?, val before: Link?)

    /** Keeps Android's only finalizer thread asleep, for less than the 10 seconds after which Android ends the app. */
    private class Sleeper(private val isAsleep: CountDownLatch) {
        protected fun finalize() {
            isAsleep.countDown()
            Thread.sleep(8_000)
        }
    }

    // Made ahead, as what the filling leaves behind is memory the handler could use. The second 0 takes the last of it.
    private val sizes = intArrayOf(1 shl 20, 1 shl 14, 1 shl 8, 0, 0)

    private var held: Link? = null

    /** To call on the main thread and crash there, so that it asks for no memory meanwhile. */
    fun fillBeforeTheHandler() {
        val handler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { crashed, thrown ->
            // Android 11 crashes itself where its finalizer thread runs out of memory, and every collection wakes it.
            stopFinalizers()
            fill()
            handler!!.uncaughtException(crashed, thrown)
        }
    }

    private fun stopFinalizers() {
        val isAsleep = CountDownLatch(1)
        dropSleeper(isAsleep)
        do Runtime.getRuntime().gc() while (!isAsleep.await(100, TimeUnit.MILLISECONDS))
    }

    /** On its own, as a debuggable app's method keeps what it made until it returns. */
    private fun dropSleeper(isAsleep: CountDownLatch) {
        val _ = Sleeper(isAsleep)
    }

    private fun fill() {
        for (size in sizes) {
            try {
                while (true) held = Link(if (size == 0) null else ByteArray(size), held)
            } catch (_: OutOfMemoryError) {
                // Full for this size.
            }
        }
    }
}

/** Crashes its process soon after it was started. */
class TestService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Only once Android knows the start was handled, or it would start the service again.
        val _ = Handler(mainLooper).postDelayed({ error("boom ${TestActivity.IN_OTHER_PROCESS}") }, 500)
        return START_NOT_STICKY
    }
}

class OtherActivity : Activity()
