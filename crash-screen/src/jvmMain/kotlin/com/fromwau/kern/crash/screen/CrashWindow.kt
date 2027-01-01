package com.fromwau.kern.crash.screen

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.window.FrameWindowScope
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import kotlinx.coroutines.delay
import java.awt.EventQueue
import java.awt.GraphicsEnvironment
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import java.awt.Window as AwtWindow

/** How long the app's UI thread gets to hide its windows, which a deadlocked one never does. */
private val HIDE_LIMIT = 2.seconds

/** Well over a cold start of Compose on a slow machine. */
private val SHOW_LIMIT = 20.seconds
private val SHOWING_POLL = 20.milliseconds

/** How a crash window ended. */
internal enum class CrashChoice {
    Restart,

    /** The button, or the window was closed. */
    Quit,

    /** No window could be shown, or it threw. */
    NoWindow,
}

/** A window of this module's as a user sees it, with its buttons to press. */
internal class ShownWindow(
    val restart: (() -> Unit)?,
    val close: () -> Unit,
)

/** Called on the UI thread for each window of this module's once it shows. Only a test sets it. */
internal val onWindowShown = AtomicReference<((ShownWindow) -> Unit)?>(null)

internal val CrashReport.windowTitle: String get() = "$app stopped"

/**
 * Hides the app's windows and shows [report] in one of its own until the user is done with it. It blocks, so call it
 * off the UI thread.
 */
internal fun showCrashWindow(
    report: CrashReport,
    canRestart: Boolean,
): CrashChoice {
    if (GraphicsEnvironment.isHeadless()) return CrashChoice.NoWindow

    // Hidden, not closed: Compose's application ends the process once its last window is gone.
    val _ = within(HIDE_LIMIT) { EventQueue.invokeAndWait { hideWindowsExcept(null) } }

    val choice = CompletableFuture<CrashChoice>()
    val isShownOrOver = CountDownLatch(1)
    val choose = { chosen: CrashChoice ->
        val _ = choice.complete(chosen)
        isShownOrOver.countDown()
    }
    val fail = { thrown: Throwable ->
        choose(CrashChoice.NoWindow)
        thrown.printStackTrace()
    }
    newThread("kern crash window", keepsProcess = false) {
        try {
            application(exitProcessOnExit = false) {
                HandlingWindowErrors(fail) {
                    CrashWindow(
                        report = report,
                        onShown = { isShownOrOver.countDown() },
                        onRestart = if (canRestart) ({ choose(CrashChoice.Restart) }) else null,
                        onQuit = { choose(CrashChoice.Quit) },
                    )
                }
            }
            choose(CrashChoice.NoWindow)
        } catch (thrown: Throwable) {
            fail(thrown)
        }
    }.start()

    if (!isShownOrOver.await(SHOW_LIMIT.inWholeMilliseconds, TimeUnit.MILLISECONDS)) choose(CrashChoice.NoWindow)
    return choice.get()
}

@Composable
private fun CrashWindow(
    report: CrashReport,
    onShown: () -> Unit,
    onRestart: (() -> Unit)?,
    onQuit: () -> Unit,
) {
    Window(
        onCloseRequest = onQuit,
        title = report.windowTitle,
    ) {
        CrashTheme {
            CrashScreen(
                report = report,
                modifier = Modifier.fillMaxSize(),
                onRestart = onRestart,
                onClose = onQuit,
            )
        }
        WhenShowing {
            onShown()
            // Compose shows a window a moment after composing it, so one of the app's may have come up since.
            hideWindowsExcept(window)
            onWindowShown.get()?.invoke(ShownWindow(restart = onRestart, close = onQuit))
        }
    }
}

/** Calls [action] once this window is on the screen. */
@Composable
internal fun FrameWindowScope.WhenShowing(action: () -> Unit) {
    LaunchedEffect(Unit) {
        while (!window.isShowing) delay(SHOWING_POLL)
        action()
    }
}

/** Hides every window but [kept] and those it owns. */
private fun hideWindowsExcept(kept: AwtWindow?) {
    AwtWindow.getWindows()
        .filter { it.isVisible && (kept == null || (it !== kept && it.owner !== kept)) }
        .forEach { window ->
            try {
                window.isVisible = false
            } catch (_: Exception) {
                // The app's own window may throw; the others are still to be hidden.
            }
        }
}
