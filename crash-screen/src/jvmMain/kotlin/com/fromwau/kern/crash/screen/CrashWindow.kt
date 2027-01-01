package com.fromwau.kern.crash.screen

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.window.FrameWindowScope
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import kotlinx.coroutines.delay
import java.awt.AWTEvent
import java.awt.EventQueue
import java.awt.GraphicsEnvironment
import java.awt.Toolkit
import java.awt.event.AWTEventListener
import java.awt.event.ComponentEvent
import java.awt.event.WindowEvent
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

    /** No window could be shown, it threw, or the app's own code closed it. */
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
 * Hides the app's windows and shows [report] in one of its own until the user is done with it, for which there is no
 * limit. It blocks, so call it off the UI thread.
 */
internal fun showCrashWindow(
    report: CrashReport,
    canRestart: Boolean,
): CrashChoice {
    if (GraphicsEnvironment.isHeadless()) return CrashChoice.NoWindow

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
    val onlyWindow = OnlyWindow(onGone = { choose(CrashChoice.NoWindow) })
    val _ = within(HIDE_LIMIT) { onlyWindow.takeOver() }

    newThread("kern crash window", keepsProcess = false) {
        try {
            application(exitProcessOnExit = false) {
                HandlingWindowErrors(fail) {
                    CrashWindow(
                        report = report,
                        onCreated = onlyWindow::keep,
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
    onCreated: (AwtWindow) -> Unit,
    onShown: () -> Unit,
    onRestart: (() -> Unit)?,
    onQuit: () -> Unit,
) {
    Window(
        onCloseRequest = onQuit,
        title = report.windowTitle,
    ) {
        // While composing, which is before the window shows and would be hidden as one of the app's.
        val _ = remember(window) { onCreated(window) }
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

/**
 * Keeps the crash window the only one on the screen until the process ends, as an app slow to start may open its first
 * one long after the crash. Calls [onGone] once the crash window itself was closed or hidden by the app's code, which
 * leaves nobody to end the process.
 */
private class OnlyWindow(private val onGone: () -> Unit) : AWTEventListener {
    private val kept = AtomicReference<AwtWindow?>(null)

    /** Hides the windows there are, and from here on each other one as it shows. Not for the UI thread. */
    fun takeOver() {
        val events = AWTEvent.WINDOW_EVENT_MASK or AWTEvent.COMPONENT_EVENT_MASK
        Toolkit.getDefaultToolkit().addAWTEventListener(this, events)
        EventQueue.invokeAndWait { AwtWindow.getWindows().forEach(::hideUnlessKept) }
    }

    fun keep(window: AwtWindow) = kept.set(window)

    override fun eventDispatched(event: AWTEvent) {
        val window = event.source as? AwtWindow ?: return
        when (event.id) {
            // Opened comes the first time alone, shown every time.
            WindowEvent.WINDOW_OPENED, ComponentEvent.COMPONENT_SHOWN -> hideUnlessKept(window)
            WindowEvent.WINDOW_CLOSED, ComponentEvent.COMPONENT_HIDDEN ->
                if (window === kept.get() && !window.isShowing) onGone()
        }
    }

    // Hidden, not closed: Compose's application ends the process once its last window is gone.
    private fun hideUnlessKept(window: AwtWindow) {
        val own = kept.get()
        val isOwn = own != null && generateSequence(window) { it.owner }.any { it === own }
        if (isOwn || !window.isVisible) return
        try {
            window.isVisible = false
        } catch (_: Exception) {
            // The app's own window may throw; the others are still to be hidden.
        }
    }
}
