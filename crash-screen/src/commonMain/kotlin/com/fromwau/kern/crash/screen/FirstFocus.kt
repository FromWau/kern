package com.fromwau.kern.crash.screen

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusTarget

/**
 * Gives a [CrashScreen] the focus as it opens, without a mark on the screen, so that the keys scroll its report before
 * anything was clicked. Only for a screen of this module's own: in an app's layout it would take the focus from the app.
 */
@Composable
internal fun rememberFirstFocus(): Modifier {
    val requester = remember { FocusRequester() }
    LaunchedEffect(requester) {
        val _ = requester.requestFocus()
    }
    return Modifier
        .focusRequester(requester)
        .focusTarget()
}
