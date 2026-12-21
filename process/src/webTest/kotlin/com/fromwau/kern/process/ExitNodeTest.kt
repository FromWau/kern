@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.process

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails

class ExitNodeTest {
    // process.exit is swapped for a recorder that throws, so the test run itself goes on.
    @Test
    fun `exit hands Node's process exit the code as it is`() {
        recordProcessExit()
        try {
            assertFails { exit(300) }
        } finally {
            restoreProcessExit()
        }
        assertEquals("300", recordedExitCodes())
    }
}

private fun recordProcessExit(): Unit = js(
    "{ globalThis.kernExitCodes = []; globalThis.kernRealExit = process.exit; " +
        "process.exit = (code) => { globalThis.kernExitCodes.push(code); throw new Error('recorded') } }",
)

private fun restoreProcessExit(): Unit = js("{ process.exit = globalThis.kernRealExit }")

private fun recordedExitCodes(): String = js("globalThis.kernExitCodes.join(',')")
