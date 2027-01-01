package com.fromwau.kern.crash.screen

import com.fromwau.kern.dirs.AppId
import com.fromwau.kern.dirs.BaseDirs
import com.fromwau.kern.dirs.DirsError
import com.fromwau.kern.fs.deleteRecursively
import com.fromwau.kern.fs.exists
import com.fromwau.kern.fs.list
import com.fromwau.kern.fs.permissions
import com.fromwau.kern.fs.readText
import com.fromwau.kern.fs.test.scratchDir
import com.fromwau.kern.fs.writeText
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertSuccess
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FileReportStoreTest {
    private val scratch = scratchDir()
    private val file = scratch / "crash.json"
    private val store = FileReportStore(scratch)

    @AfterTest
    fun cleanUp() {
        scratch.deleteRecursively().assertSuccess()
    }

    @Test
    fun `a saved report loads as it was`() {
        assertTrue(store.save(someReport()))

        assertEquals(someReport(), FileReportStore(scratch).load())
    }

    @Test
    fun `the newest report wins`() {
        assertTrue(store.save(someReport(message = "first")))
        assertTrue(store.save(someReport(message = "second")))

        assertEquals("second", store.load()?.message)
        assertEquals(listOf(file), scratch.list().assertSuccess())
    }

    @Test
    fun `a broken file loads as null and is deleted`() {
        val _ = file.writeText("{\"version\":1,\"app\":").assertSuccess()

        assertNull(store.load())
        assertFalse(file.exists())
    }

    @Test
    fun `a file far too large loads as null and is deleted`() {
        val _ = file.writeText(someReport().toSavedText() + " ".repeat(MAX_SAVED_BYTES)).assertSuccess()

        assertNull(store.load())
        assertFalse(file.exists())
    }

    @Test
    fun `a file with an unknown field still loads`() {
        assertTrue(store.save(someReport()))
        val text = file.readText().assertSuccess()
        val _ = file.writeText(text.replaceFirst("{", "{\"later\":true,")).assertSuccess()

        assertEquals(someReport(), store.load())
    }

    @Test
    fun `clear leaves nothing`() {
        assertTrue(store.save(someReport()))

        store.clear()

        assertNull(store.load())
        assertEquals(emptyList(), scratch.list().assertSuccess())
        store.clear()
    }

    @Test
    fun `save into a missing folder makes it`() {
        val store = FileReportStore(scratch / "state" / "echo")

        assertNull(store.load())
        assertTrue(store.save(someReport()))
        assertEquals(someReport(), store.load())
    }

    @Test
    fun `save is false where a file is in place of the folder`() {
        val _ = (scratch / "echo").writeText("").assertSuccess()
        val store = FileReportStore(scratch / "echo")

        assertFalse(store.save(someReport()))
        assertNull(store.load())
    }

    @Test
    fun `a folder in place of the file loads as null and stays`() {
        val _ = (file / "kept").writeText("").assertSuccess()

        assertNull(store.load())
        assertFalse(store.save(someReport()))
        store.clear()
        assertTrue((file / "kept").exists())
    }

    @Test
    fun `only the user may read the file`() {
        assertTrue(store.save(someReport()))

        // Null on Windows, which has no permission bits.
        val bits = file.permissions().assertSuccess()?.bits ?: return
        assertEquals(0b110_000_000, bits)
    }

    @Test
    fun `the state folder is the one kern dirs names for the app`() {
        val app = someApp()

        assertEquals(Ok(scratch / "state" / "echo"), app.stateFolder(BaseDirs.under(scratch)))
    }

    @Test
    fun `an id that names no folder is NoFolder`() {
        val app = CrashApp(AppId("com", "fromwau", "a/b"), ownPackage = "com.fromwau.echo")

        val answer = app.stateFolder(BaseDirs.under(scratch))

        assertEquals(Err(CrashScreenError.NoFolder(DirsError.InvalidAppName("a/b"))), answer)
    }
}
