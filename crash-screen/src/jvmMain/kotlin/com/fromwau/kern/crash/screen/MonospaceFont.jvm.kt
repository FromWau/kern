@file:OptIn(ExperimentalTextApi::class)

package com.fromwau.kern.crash.screen

import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.font.FontFamily
import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.hostOs

// On Linux Compose knows three fonts by name and shows a proportional one where none is installed. fontconfig knows
// whichever there is as "monospace".
internal actual val MonospaceFont: FontFamily = when (hostOs) {
    HostOs.Windows, is HostOs.Apple -> FontFamily.Monospace
    else -> FontFamily("monospace")
}
