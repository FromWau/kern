@file:OptIn(ExperimentalComposeUiApi::class)

package com.fromwau.kern.crash.screen

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.window.LocalWindowExceptionHandlerFactory
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowExceptionHandler
import androidx.compose.ui.window.WindowExceptionHandlerFactory

@Composable
internal actual fun SavedReportScreen(
    report: CrashReport,
    onContinue: () -> Unit,
) {
    HandlingWindowErrors(::endAfterSavedReportFailed) {
        Window(
            onCloseRequest = onContinue,
            title = report.windowTitle,
        ) {
            CrashTheme {
                CrashScreen(
                    report = report,
                    modifier = Modifier.fillMaxSize(),
                    onClose = onContinue,
                    closeLabel = "Continue",
                )
            }
            WhenShowing { onWindowShown.get()?.invoke(ShownWindow(restart = null, close = onContinue)) }
        }
    }
}

// Compose hands a rethrown one to the thread's handler, which is the crash screen's.
@Composable
internal actual fun CatchingWindowErrors(content: @Composable () -> Unit) =
    HandlingWindowErrors({ throw it }, content)

/** Shows [content], with [onThrow] called for each throw in a window of it instead of Compose's error dialog. */
@Composable
internal fun HandlingWindowErrors(
    onThrow: (Throwable) -> Unit,
    content: @Composable () -> Unit,
) {
    val factory = remember(onThrow) {
        WindowExceptionHandlerFactory { WindowExceptionHandler { thrown -> onThrow(thrown) } }
    }
    CompositionLocalProvider(LocalWindowExceptionHandlerFactory provides factory, content = content)
}
