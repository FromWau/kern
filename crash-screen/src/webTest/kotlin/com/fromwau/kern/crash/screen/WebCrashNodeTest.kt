package com.fromwau.kern.crash.screen

import com.fromwau.kern.dirs.AppId
import com.fromwau.kern.result.Err
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class WebCrashNodeTest {
    @Test
    fun `Node has no page to show a report on`() {
        val crashScreens = CrashScreens()

        assertFalse(crashScreens.isCrashProcess)
        assertEquals(
            Err(CrashScreenError.Unsupported),
            crashScreens.install(CrashApp(AppId("com", "fromwau", "echo"), ownPackage = "com.fromwau.echo")),
        )
    }
}
