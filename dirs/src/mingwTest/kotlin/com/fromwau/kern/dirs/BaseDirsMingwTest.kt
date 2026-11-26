@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.dirs

import com.fromwau.kern.env.SystemVariables
import com.fromwau.kern.result.assertSuccess
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.wcstr
import kotlinx.io.files.Path
import platform.posix._wputenv
import kotlin.test.Test
import kotlin.test.assertEquals

class BaseDirsMingwTest {
    @Test
    fun `a folder whose name is not ASCII reads as it is set`() {
        val config = "C:\\Users\\J\u00FCrgen \u65E5\u672C\\AppData\\Roaming"
        val before = SystemVariables["APPDATA"]
        check(_wputenv("APPDATA=$config".wcstr) == 0) { "_wputenv failed" }
        try {
            assertEquals(Path(config), BaseDirsFactory().create().assertSuccess().configHome)
        } finally {
            // An empty value removes the variable, as it was when the test started without one.
            check(_wputenv("APPDATA=${before.orEmpty()}".wcstr) == 0) { "_wputenv failed" }
        }
    }
}
