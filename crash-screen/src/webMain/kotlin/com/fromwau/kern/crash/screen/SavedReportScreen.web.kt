package com.fromwau.kern.crash.screen

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

@Composable
internal actual fun SavedReportScreen(
    report: CrashReport,
    onContinue: () -> Unit,
) {
    CrashTheme {
        CrashScreen(
            report = report,
            modifier = Modifier.fillMaxSize(),
            onRestart = onContinue,
        )
    }
}

@Composable
internal actual fun CatchingWindowErrors(content: @Composable () -> Unit) = content()
