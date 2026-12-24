@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.fs

import com.fromwau.kern.host.NativeUnavailable
import com.fromwau.kern.path.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

// On Node too: without the process global, which is what isNode() reads, it answers as a browser does.
class BrowserGateTest {
    private val path = Path("/tmp/kern-browser/a.txt")

    @Test
    fun `every call answers Unsupported Browser where there is no Node`() {
        val answers = withoutNode { answersOf(everyResultCall(path, other = Path("/tmp/kern-browser/b.txt"))) }
        assertEquals(emptyMap(), notUnsupported(answers, NativeUnavailable.Browser))
    }

    @Test
    fun `the calls with no error channel answer as for a path that cannot be looked up where there is no Node`() {
        assertEquals(plainAnswersWithoutFiles(path), withoutNode { answersOf(everyPlainCall(path)) })
    }

    @Test
    fun `on Node the gate lets a path through`() {
        assertNull(unsupportedHere(path))
    }
}

private inline fun <T> withoutNode(block: () -> T): T {
    val process = hideProcess()
    try {
        return block()
    } finally {
        restoreProcess(process)
    }
}

private fun hideProcess(): JsAny? =
    js("(() => { const p = globalThis.process; globalThis.process = undefined; return p || null })()")

private fun restoreProcess(process: JsAny?): Unit = js("globalThis.process = process")
