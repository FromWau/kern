package com.fromwau.kern.permissions

import com.fromwau.kern.dirs.AppDirs
import com.fromwau.kern.fs.deleteRecursively
import com.fromwau.kern.fs.div
import com.fromwau.kern.fs.test.scratchDir
import com.fromwau.kern.fs.writeText
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.test.support.CountingDispatcher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** Where the desktop [SystemPermissions] reads and writes its record. */
class DesktopDispatcherTest {
    private val root = scratchDir()
    private val dirs = AppDirs(
        config = root / "config",
        data = root / "data",
        state = root / "state",
        cache = root / "cache",
        temp = root / "temp",
    )
    private val record = dirs.config / "permissions.json"

    @AfterTest
    fun cleanUp() {
        root.deleteRecursively().assertSuccess()
    }

    @Test
    fun `a request answered from the record reads it on the dispatcher given`() = runTest {
        record.writeText("""{"granted":["camera"],"revoked":[]}""").assertSuccess()
        val io = CountingDispatcher(StandardTestDispatcher(testScheduler))
        val permissions = SystemPermissions(dirs, ask = { error("asked") }, dispatcher = io)

        assertEquals(Granted.Fully, permissions.request(Permission.Camera).assertSuccess())

        assertEquals(1, io.dispatched)
    }

    @Test
    fun `grants reads the record on the dispatcher given`() = runTest {
        record.writeText("""{"granted":["camera"],"revoked":[]}""").assertSuccess()
        val io = CountingDispatcher(StandardTestDispatcher(testScheduler))
        val permissions = SystemPermissions(dirs, ask = { error("asked") }, dispatcher = io)

        assertEquals(Granted.Fully, permissions.grants(Permission.Camera).first())

        assertEquals(1, io.dispatched)
    }

    @Test
    fun `a prompted request rereads and writes the record on the dispatcher given`() = runTest {
        val io = CountingDispatcher(StandardTestDispatcher(testScheduler))
        val permissions = SystemPermissions(
            dirs,
            ask = { Consent.Always },
            settings = null,
            asksIn = StandardTestDispatcher(testScheduler),
            dispatcher = io,
        )

        assertEquals(Granted.Fully, permissions.request(Permission.Camera).assertSuccess())

        // The first read, the read again before the prompt, and the write of its answer.
        assertEquals(3, io.dispatched)
        assertEquals(Consent.Always, permissions.recorded(Permission.Camera)[Permission.Camera])
    }
}
