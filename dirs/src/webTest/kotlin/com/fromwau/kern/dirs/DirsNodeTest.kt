@file:OptIn(InternalKernApi::class, ExperimentalWasmJsInterop::class)

package com.fromwau.kern.dirs

import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.hostOs
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.isSuccess
import com.fromwau.kern.text.InternalKernApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DirsNodeTest {
    @Test
    fun `the account home on Node is the one os homedir names`() {
        assertEquals(Path(nodeHomedir()), BaseDirs.accountHome())
    }

    @Test
    fun `a folder of this user with mode 0700 is private where users have ids and with 0755 is not`() {
        val folder = nodeMakeTempFolder()
        try {
            nodeChmod(folder, 0b111_000_000)
            // Windows has no user id to match the owner against, so isPrivateFolder cannot tell and answers false.
            assertEquals(hostOs != HostOs.Windows, isPrivateFolder(Path(folder)))
            nodeChmod(folder, 0b111_101_101)
            assertFalse(isPrivateFolder(Path(folder)))
        } finally {
            nodeRemoveFolder(folder)
        }
    }

    @Test
    fun `a missing folder has no status`() {
        assertNull(folderStatusOrNull(Path("/kern-dirs-no-such-folder")))
    }

    @Test
    fun `current reads the roots of the system Node runs on`() {
        assertTrue(BaseDirs.current().isSuccess())
    }
}

private fun nodeHomedir(): String = js("process.getBuiltinModule('os').homedir()")

private fun nodeMakeTempFolder(): String =
    js("process.getBuiltinModule('fs').mkdtempSync(process.getBuiltinModule('os').tmpdir() + '/kern-dirs-')")

private fun nodeChmod(
    path: String,
    mode: Int,
): Unit = js("process.getBuiltinModule('fs').chmodSync(path, mode)")

private fun nodeRemoveFolder(path: String): Unit = js("process.getBuiltinModule('fs').rmdirSync(path)")
