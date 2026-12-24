@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.fs.test

import com.fromwau.kern.fs.FileError
import com.fromwau.kern.host.NativeUnavailable
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Err
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

// On Node too: without the process global, which is what isNode() reads, it answers as a browser does.
class BrowserHelpersTest {
    @Test
    fun `chmod and setModifiedAt answer Unsupported Browser where there is no Node`() {
        val path = Path("/tmp/kern-browser/a")
        val unsupported = Err(FileError.Unsupported(path, NativeUnavailable.Browser))

        val answers = withoutNode { listOf(path.chmod(0b110_000_000), path.setModifiedAt(Instant.fromEpochSeconds(0))) }

        assertEquals(listOf(unsupported, unsupported), answers)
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
