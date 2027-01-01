@file:OptIn(ExperimentalTestApi::class, ExperimentalWasmJsInterop::class, InternalSkikoApi::class)

package com.fromwau.kern.crash.screen

import androidx.compose.material3.Text
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import com.fromwau.kern.dirs.AppId
import kotlinx.coroutines.await
import kotlinx.coroutines.test.runTest
import org.jetbrains.skiko.InternalSkikoApi
import org.jetbrains.skiko.wasm.awaitSkiko
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.Promise
import kotlin.test.Test
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CrashGateBrowserTest {
    @Test
    fun `the gate shows the saved report and after Restart the app`() = runTest {
        // In an app ComposeViewport does so: on Kotlin/JS nothing else imports Skia, which then loads in its own time.
        val _ = awaitSkiko.await()
        val app = CrashApp(AppId("com", "fromwau", "gate"), ownPackage = "com.fromwau.gate")
        val store = WebReportStore(LocalStorageStore(app.id), ReloadMark(app.id))
        assertTrue(store.save(someReport(message = "no track selected")))
        Installed.set(app, store)

        // On the web the result is the promise of the test, whose type common code does not see.
        val shown: Any = runComposeUiTest {
            setContent { CrashGate { Text("the app") } }

            onNodeWithText("IllegalStateException: no track selected").assertIsDisplayed()
            onNodeWithText("the app").assertDoesNotExist()

            onNodeWithText("Restart").performClick()

            onNodeWithText("the app").assertIsDisplayed()
            assertNull(store.load())
        }
        val _ = (shown as Promise<*>).await()
    }
}
