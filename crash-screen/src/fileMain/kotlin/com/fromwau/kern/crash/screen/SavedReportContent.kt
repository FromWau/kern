package com.fromwau.kern.crash.screen

import androidx.compose.runtime.Composable

/** What [SavedReportScreen] shows where the app goes on from the report in the same process, so without a restart. */
@Composable
internal fun SavedReportContent(
    report: CrashReport,
    onContinue: () -> Unit,
) {
    CrashTheme {
        CrashScreen(
            report = report,
            modifier = rememberFirstFocus(),
            onClose = onContinue,
            closeLabel = "Continue",
        )
    }
}
