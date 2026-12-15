@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.env

import com.fromwau.kern.host.Errno
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.host.valueHere
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import kotlin.test.Test
import kotlin.test.assertEquals

// Each test swaps a Node function for its own and puts it back before it ends.
class WorkingDirectoryNodeTest {
    @Test
    fun `the working directory is the one Node names`() {
        assertEquals(Ok(Path(nodeCwd())), workingDirectory())
    }

    @Test
    fun `a working directory in UTF-8 needs no read permission on it`() {
        val expected = Path(nodeCwd())

        val answer = withRealpathDenied { workingDirectory() }

        assertEquals(Ok(expected), answer)
    }

    @Test
    fun `a working directory Node names with the replacement character is read as its bytes`() {
        val expected = Path(nodeCwd())

        val answer = withCwdNaming("a${Char(0xFFFD)}b") { workingDirectory() }

        assertEquals(Ok(expected), answer)
    }

    @Test
    fun `a working directory not in UTF-8 the permission model may not read is Refused Denied with EACCES`() {
        val answer = withCwdNaming("a${Char(0xFFFD)}b") { withRealpathDenied { workingDirectory() } }

        assertEquals(Err(WorkingDirectoryError.Refused(SystemCause.Denied, Errno.EACCES.valueHere()!!)), answer)
    }
}

private fun nodeCwd(): String = js("process.cwd()")

private inline fun <T> withRealpathDenied(block: () -> T): T {
    val real = denyRealpath()
    try {
        return block()
    } finally {
        restoreRealpath(real)
    }
}

private inline fun <T> withCwdNaming(
    text: String,
    block: () -> T,
): T {
    val real = replaceCwd(text)
    try {
        return block()
    } finally {
        restoreCwd(real)
    }
}

// What Node throws under --permission for a call it refuses: an Error with this code and no errno.
private fun denyRealpath(): JsAny = js(
    """(() => {
        const fs = process.getBuiltinModule('fs');
        const real = fs.realpathSync.native;
        fs.realpathSync.native = (path) => {
            const e = new Error('Access to this API has been restricted');
            e.code = 'ERR_ACCESS_DENIED';
            e.permission = 'FileSystemRead';
            e.resource = String(path);
            throw e;
        };
        return real;
    })()""",
)

private fun restoreRealpath(real: JsAny): Unit = js("process.getBuiltinModule('fs').realpathSync.native = real")

private fun replaceCwd(text: String): JsAny =
    js("(() => { const real = process.cwd; process.cwd = () => text; return real })()")

private fun restoreCwd(real: JsAny): Unit = js("process.cwd = real")
