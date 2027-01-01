@file:OptIn(ExperimentalTestApi::class)

package com.fromwau.kern.crash.screen

import androidx.compose.material3.Text
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import com.fromwau.kern.dirs.AppId
import kotlin.test.Test
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CrashGateBrowserTest {
    @Test
    fun `the gate shows the saved report and after Restart the app`() = runComposeUiTest {
        val app = CrashApp(AppId("com", "fromwau", "gate"), ownPackage = "com.fromwau.gate")
        val store = WebReportStore(LocalStorageStore(app.id), ReloadMark(app.id))
        assertTrue(store.save(someReport(message = "no track selected")))
        Installed.set(app, store)

        setContent { CrashGate { Text("the app") } }

        onNodeWithText("IllegalStateException: no track selected").assertIsDisplayed()
        onNodeWithText("the app").assertDoesNotExist()

        onNodeWithText("Restart").performClick()

        onNodeWithText("the app").assertIsDisplayed()
        assertNull(store.load())
    }
}
