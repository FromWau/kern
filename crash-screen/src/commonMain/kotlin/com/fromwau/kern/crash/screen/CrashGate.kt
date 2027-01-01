package com.fromwau.kern.crash.screen

import androidx.compose.runtime.Composable
import androidx.compose.runtime.RememberObserver
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue

/**
 * Shows the report of a crash that is still waiting to be seen, and [content] once the user is done with it. Without
 * one, or without a [CrashScreens.install] before, it shows [content] at once.
 *
 * ```kotlin
 * CrashGate { App() }                                                 // Android, iOS and web
 * application { CrashGate { Window(::exitApplication) { App() } } }   // desktop: around the windows, not inside one
 * ```
 *
 * It looks for a report whenever it is composed anew, not only as the app starts. After a crash of another process of
 * an Android app, a rotation of the device can thus put the report in place of the running app.
 *
 * On the desktop it also turns off the error dialog Compose shows for a throw in a window, which would end the process
 * under the crash window.
 *
 * @param content the app. Setup that runs in here, rather than before the gate, cannot crash before the report of its
 *   last crash was seen.
 */
@Composable
public fun CrashGate(content: @Composable () -> Unit) {
    val store = remember { Installed.store }
    var waiting by remember { mutableStateOf(store?.load()) }

    CatchingWindowErrors {
        val report = waiting
        if (report == null) {
            content()
        } else {
            WhileShowingReport { onDone ->
                SavedReportScreen(
                    report = report,
                    onContinue = {
                        store?.clear()
                        // Before the app composes, whose crash is one to save again.
                        onDone()
                        waiting = null
                    },
                )
            }
        }
    }
}

/**
 * Shows [content] with [Installed.isShowingReport] set, its first composition included, until it leaves or calls the
 * function it is given.
 */
@Composable
internal fun WhileShowingReport(content: @Composable (onDone: () -> Unit) -> Unit) {
    val mark = remember { ShowingMark() }
    content(mark::close)
}

/** Counts as an open gate from the moment it is made, since an effect would run only after a composition that worked. */
private class ShowingMark : RememberObserver {
    private var isOpen = true

    init {
        Installed.gateOpened()
    }

    fun close() {
        if (!isOpen) return
        isOpen = false
        Installed.gateClosed()
    }

    override fun onRemembered() = Unit

    override fun onForgotten() = close()

    // The composition threw, and the crash handler, which comes next, is to see what was showing.
    override fun onAbandoned() = Unit
}

/** Shows [report], left by an earlier run, until the user presses the button that calls [onContinue]. */
@Composable
internal expect fun SavedReportScreen(
    report: CrashReport,
    onContinue: () -> Unit,
)

/** Shows [content], whose throws in a desktop window reach the crash screen rather than a dialog of Compose's. */
@Composable
internal expect fun CatchingWindowErrors(content: @Composable () -> Unit)
