package com.fromwau.kern.crash.screen

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.fromwau.kern.result.getOrNull
import java.io.File
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Shows the report of a crash, in a process of its own. [CrashScreens] opens it; it is public only because Android
 * creates it, and there is nothing in it for your app to call.
 */
public class CrashActivity : ComponentActivity() {
    private val crash by viewModels<CrashViewModel> {
        viewModelFactory { initializer { CrashViewModel(applicationContext, intent) } }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // The manifest can name one theme only, and no platform theme from API 26 on follows the dark mode.
        if (isNight()) setTheme(android.R.style.Theme_Material_NoActionBar)
        super.onCreate(savedInstanceState)
        val report = crash.report
        if (report == null) {
            finishAndRemoveTask()
            return
        }

        enableEdgeToEdge()
        val _ = onBackPressedDispatcher.addCallback(this) { quit() }
        setContent {
            LaunchedEffect(crash.isRestarted) {
                // Not finishAndRemoveTask: the restarted app may already live in this task.
                if (crash.isRestarted) finish()
            }
            CrashTheme {
                CrashScreen(
                    report = report,
                    onRestart = if (crash.canRestart) crash::restart else null,
                    onClose = ::quit,
                )
            }
        }
    }

    private fun quit() {
        crash.discardReport()
        finishAndRemoveTask()
    }

    private fun isNight(): Boolean =
        resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
}

/** What outlives a rotation: the report, and a restart that still waits. */
internal class CrashViewModel(private val context: Context, intent: Intent) : ViewModel() {
    private val store = reportStore(context).getOrNull()
    private val crashedProcess = intent.crashedProcessOrNull()
    private val launcher: Intent? = context.packageManager.getLaunchIntentForPackage(context.packageName)
    private var restarting: Job? = null

    val report: CrashReport? = intent.unsavedReportOrNull() ?: store?.load()

    val canRestart: Boolean = launcher != null

    /** Whether the app was started again, so that the screen can go. */
    var isRestarted: Boolean by mutableStateOf(false)
        private set

    fun restart() {
        if (launcher == null || restarting != null) return
        restarting = viewModelScope.launch {
            // Started earlier, Android would put the app into the process that is about to end.
            crashedProcess?.let { awaitEnd(it) }
            discardReport()
            context.startActivity(launcher.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            isRestarted = true
        }
    }

    fun discardReport() {
        store?.clear()
    }

    // Android hides the processes of other apps in /proc, so an id one of them was given since reads as ended.
    private suspend fun awaitEnd(pid: Int) = withContext(Dispatchers.IO) {
        val process = File("/proc/$pid")
        val _ = withTimeoutOrNull(OLD_PROCESS_TIMEOUT) {
            while (process.exists()) delay(POLL_INTERVAL)
        }
    }

    private companion object {
        val OLD_PROCESS_TIMEOUT = 5.seconds
        val POLL_INTERVAL = 50.milliseconds
    }
}
