package com.fromwau.kern.crash.screen

import com.fromwau.kern.dirs.AppId
import com.fromwau.kern.dirs.BaseDirs
import com.fromwau.kern.dirs.DirsError
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.io.File
import java.io.IOException
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FileReportStoreTest {
    private val scratch = scratchFolder()
    private val file = File(scratch, "crash.json")
    private val store = storeIn(scratch)

    private fun storeIn(folder: File) = FileReportStore(folder.toKernPath())

    private fun namesIn(folder: File): List<String> = checkNotNull(folder.list()).sorted()

    @AfterTest
    fun cleanUp() {
        assertTrue(scratch.deleteRecursively())
    }

    @Test
    fun `a saved report loads as it was`() {
        assertTrue(store.save(someReport()))

        assertEquals(someReport(), storeIn(scratch).load())
    }

    @Test
    fun `text beyond ASCII and half a surrogate pair load as they were`() {
        val report = someReport(message = "caf\u00e9 \uD83D\uDE00 \uD83D")

        assertTrue(store.save(report))

        assertEquals(report, store.load())
    }

    @Test
    fun `the newest report wins`() {
        assertTrue(store.save(someReport(message = "first")))
        assertTrue(store.save(someReport(message = "second")))

        assertEquals("second", store.load()?.message)
        assertEquals(listOf("crash.json"), namesIn(scratch))
    }

    @Test
    fun `a broken file loads as null and is deleted`() {
        file.writeText("{\"version\":1,\"app\":")

        assertNull(store.load())
        assertFalse(file.exists())
    }

    @Test
    fun `a file far too large loads as null and is deleted`() {
        file.writeText(someReport().toSavedText() + " ".repeat(MAX_SAVED_BYTES))

        assertNull(store.load())
        assertFalse(file.exists())
    }

    @Test
    fun `a file of the largest size loads`() {
        val text = someReport().toSavedText()
        file.writeText(text + " ".repeat(MAX_SAVED_BYTES - text.encodeToByteArray().size))

        assertEquals(someReport(), store.load())
    }

    @Test
    fun `nothing is saved after a clear for good`() {
        assertTrue(store.save(someReport()))

        store.clearForGood()

        assertFalse(store.save(someReport()))
        assertEquals(emptyList(), namesIn(scratch))
    }

    @Test
    fun `clear leaves nothing`() {
        assertTrue(store.save(someReport()))

        store.clear()

        assertNull(store.load())
        assertEquals(emptyList(), namesIn(scratch))
        store.clear()
    }

    @Test
    fun `clear deletes what a save left that was cut off by the end of its process`() {
        val ended = ProcessBuilder(sleepCommand("0")).start()
        assertEquals(0, ended.waitFor())
        val running = ProcessBuilder(sleepCommand("60000")).start()
        try {
            val own = "crash.${ProcessHandle.current().pid()}.tmp"
            val kept = listOf("crash.${running.pid()}.tmp", "crash.other.tmp", "notes.${ended.pid()}.tmp").sorted()
            for (name in kept + "crash.${ended.pid()}.tmp" + own) File(scratch, name).writeText("{")

            store.clear()

            assertEquals(kept, namesIn(scratch))
        } finally {
            val _ = running.destroyForcibly().waitFor()
        }
    }

    @Test
    fun `a state folder that is a symlink takes a report`() {
        val target = File(scratch, "target").apply { assertTrue(mkdir()) }
        val link = File(scratch, "link")
        assumeTrue(makeSymlink(link, target), "this system refuses to make a symlink, as Windows may")

        assertTrue(storeIn(link).save(someReport()))

        assertEquals(someReport(), storeIn(target).load())
        assertTrue(Files.isSymbolicLink(link.toPath()))
    }

    private fun makeSymlink(
        link: File,
        target: File,
    ): Boolean = try {
        val _ = Files.createSymbolicLink(link.toPath(), target.toPath())
        true
    } catch (_: IOException) {
        false
    } catch (_: UnsupportedOperationException) {
        false
    }

    @Test
    fun `save into a missing folder makes it`() {
        val store = storeIn(File(scratch, "state/echo"))

        assertNull(store.load())
        assertTrue(store.save(someReport()))
        assertEquals(someReport(), store.load())
    }

    @Test
    fun `save is false where a file is in place of the folder`() {
        val inPlace = File(scratch, "echo").apply { writeText("") }
        val store = storeIn(inPlace)

        assertFalse(store.save(someReport()))
        assertNull(store.load())
        assertTrue(inPlace.isFile)
    }

    @Test
    fun `a folder in place of the file loads as null and stays`() {
        assertTrue(file.mkdir())
        File(file, "kept").writeText("")

        assertNull(store.load())
        assertFalse(store.save(someReport()))
        store.clear()
        assertEquals(listOf("kept"), namesIn(file))
        assertEquals(listOf("crash.json"), namesIn(scratch), "a failed save left its own file")
    }

    @Test
    fun `an empty folder in place of the file stays too`() {
        assertTrue(file.mkdir())

        assertNull(store.load())
        assertFalse(store.save(someReport()))
        store.clear()
        assertTrue(file.isDirectory)
    }

    @Test
    fun `an interrupted thread loads the report and stays interrupted`() {
        assertTrue(store.save(someReport()))

        Thread.currentThread().interrupt()
        val loaded = store.load()
        val isInterrupted = Thread.interrupted()

        assertEquals(someReport(), loaded)
        assertTrue(isInterrupted)
    }

    @Test
    fun `only the user may read the file and the folders made for it`() {
        // Windows has no such permissions: what is made there takes the rights of the folder it is in.
        if ("posix" !in FileSystems.getDefault().supportedFileAttributeViews()) return
        val state = File(scratch, "state")

        assertTrue(storeIn(File(state, "echo")).save(someReport()))

        val made = listOf(state, File(state, "echo"), File(state, "echo/crash.json"))
        val permissions = made.map { PosixFilePermissions.toString(Files.getPosixFilePermissions(it.toPath())) }
        assertEquals(listOf("rwx------", "rwx------", "rw-------"), permissions)
    }

    @Test
    fun `the state folder is the one kern dirs names for the app`() {
        val root = scratch.toKernPath()

        assertEquals(Ok(root / "state" / "echo"), someApp().stateFolder(BaseDirs.under(root)))
    }

    @Test
    fun `an id that names no folder is NoFolder`() {
        val app = CrashApp(AppId("com", "fromwau", "a/b"), ownPackage = "com.fromwau.echo")

        val answer = app.stateFolder(BaseDirs.under(scratch.toKernPath()))

        assertEquals(Err(CrashScreenError.NoFolder(DirsError.InvalidAppName("a/b"))), answer)
    }
}
