package com.fromwau.kern.crash.screen

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
            DisposableEffect(Unit) {
                Installed.isShowingReport = true
                onDispose { Installed.isShowingReport = false }
            }
            SavedReportScreen(
                report = report,
                onContinue = {
                    store?.clear()
                    waiting = null
                },
            )
        }
    }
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
