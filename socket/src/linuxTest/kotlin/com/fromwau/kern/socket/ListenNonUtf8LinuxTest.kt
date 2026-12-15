package com.fromwau.kern.socket

import com.fromwau.kern.fs.FileType
import com.fromwau.kern.fs.deleteRecursively
import com.fromwau.kern.fs.info
import com.fromwau.kern.fs.list
import com.fromwau.kern.fs.test.scratchDir
import com.fromwau.kern.path.OsString
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertSuccess
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** A private listen whose folder is named by bytes that are no UTF-8, which Linux keeps as they are. */
class ListenNonUtf8LinuxTest {
    private val scratch = scratchDir()

    @AfterTest
    fun tearDown() {
        scratch.deleteRecursively().assertSuccess()
    }

    @Test
    fun `listenPrivately at a name not in UTF-8 listens there`() = runBlocking<Unit> {
        val name = checkNotNull(OsString.fromEncodedBytesOrNull(byteArrayOf(0x63, 0x61, 0x66, 0xE9.toByte())))
        val folder = scratch / name
        val path = folder / "s.sock"

        UnixSocketServer.listenPrivately(path).assertSuccess().use {
            assertEquals(Ok(listOf(path)), folder.list())
            assertEquals(FileType.Socket, path.info().assertSuccess().type)
        }
    }
}
