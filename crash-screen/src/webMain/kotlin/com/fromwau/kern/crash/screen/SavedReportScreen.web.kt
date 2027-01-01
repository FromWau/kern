package com.fromwau.kern.crash.screen

import androidx.compose.runtime.Composable

@Composable
internal actual fun SavedReportScreen(
    report: CrashReport,
    onContinue: () -> Unit,
) {
    CrashTheme {
        CrashScreen(
            report = report,
            onRestart = onContinue,
        )
    }
}

@Composable
internal actual fun CatchingWindowErrors(content: @Composable () -> Unit) = content()
