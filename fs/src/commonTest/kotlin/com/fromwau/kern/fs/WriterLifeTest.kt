package com.fromwau.kern.fs

import com.fromwau.kern.fs.test.chmod
import com.fromwau.kern.host.NativeUnavailable
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.result.flatMap
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

class WriterLifeTest {
    private val dir = newTempDir()
    private val rootPath = (dir / "root").also { createDirectoriesRaw(it) }
    private val root = rootPath.realPath().assertSuccess()
    private val writer = rootPath.writer().assertSuccess()

    @AfterTest
    fun cleanUp() {
        writer.close()
        if (chmodHere && followedExists(rootPath)) rootPath.chmod(0b111_000_000).assertSuccess()
        dir.deleteTree()
    }

    private val closed = Err(FileError.Closed(root))

    @Test
    fun `a writer holds its root open between calls`() {
        if (!rootsHeldOpen) return println(NO_ROOT_HELD)
        val held = heldOpenCount(root) ?: return
        assertEquals(1, held)
    }

    @Test
    fun `a closed writer holds its root no more`() {
        writer.close()
        val held = heldOpenCount(root) ?: return
        assertEquals(0, held)
    }

    @Test
    fun `a removed root keeps its file key from a new folder at its path while the writer lives`() {
        if (wasiRuntime != null) return println(NO_ROOT_HELD_UNDER_WASI)
        val before = root.fileKey()
        fileCalls.delete(rootPath, mustExist = true)
        createDirectoriesRaw(rootPath)

        assertNotEquals(before, rootPath.fileKey())
        assertEquals(Err(FileError.FolderReplaced(root)), writer.writeText("notes.txt", "new"))
    }

    @Test
    fun `a closed writer is Closed for a lock or a stage even where no lock can be taken`() {
        writer.close()

        assertEquals(closed, writer.tryLock(OsString("app.lock"), ::noLockHere))
        assertEquals(closed, writer.makeStage(OsString("pkg"), ::noLockHere))
    }

    @Test
    fun `a name that leaves the root is InvalidRelativePath for a lock even where no lock can be taken`() {
        val problem = RelativePathProblem.BadName(0, OsString(".."), NameProblem.DotDot)
        val refused = FileError.InvalidRelativePath(root, OsString("../app.lock"), problem)

        assertEquals(Err(refused), writer.tryLock(OsString("../app.lock"), ::noLockHere))
    }

    @Test
    fun `every call on a closed writer is Closed`() {
        (rootPath / "notes.txt").writeRaw("old")
        val source = (dir / "source.txt").writeRaw("copied")
        writer.close()

        assertEquals(closed, writer.writeText("notes.txt", "new"))
        assertEquals(closed, writer.copyFrom(source, "copy.txt"))
        assertEquals(closed, writer.readText("notes.txt"))
        assertEquals(closed, writer.list())
        assertEquals(closed, writer.info("notes.txt"))
        assertEquals(closed, writer.delete("notes.txt"))
        assertEquals(closed, writer.move("notes.txt", "moved.txt"))
        assertEquals(closed, writer.createDirectories("sub"))
        assertEquals(closed, writer.openAppend("notes.txt"))
        assertEquals(closed, writer.tryLock("app.lock"))
        assertEquals(closed, writer.writer("sub"))
        assertEquals(closed, writer.createDirectoryAtomically("pkg") { Ok(Unit) })
        assertEquals(closed, writer.reader.readText("notes.txt"))
        assertEquals(closed, writer.writeText("../bad", "new"))
        assertEquals(mapOf("notes.txt" to "old"), rootPath.tree())
    }

    @Test
    fun `a second close changes nothing`() {
        writer.close()
        writer.close()

        assertEquals(closed, writer.list())
    }

    @Test
    fun `a child writer keeps working once its parent is closed`() {
        val child = writer.writer("sub").assertSuccess()
        val childRoot = root / "sub"
        writer.close()

        child.use {
            assertEquals(Ok(WriteWay.Renamed), it.writeText("notes.txt", "new").way())
            heldOpenCount(root)?.let { held -> assertEquals(1, held) }
            heldOpenCount(childRoot)?.let { held -> assertEquals(1, held) }
        }
        heldOpenCount(root)?.let { assertEquals(0, it) }
        heldOpenCount(childRoot)?.let { assertEquals(0, it) }
        assertEquals("new", (rootPath / "sub" / "notes.txt").readRaw())
    }

    @Test
    fun `closing a child leaves its parent working`() {
        writer.writer("sub").assertSuccess().close()

        assertEquals(Ok(WriteWay.Renamed), writer.writeText("notes.txt", "new").way())
    }

    @Test
    fun `a placed stage holds its folder no more`() {
        if (!locksHere) return println(NO_LOCKS)
        val placed = writer.createDirectoryAtomically("pkg") { stage ->
            heldOpenCount(stage.root)?.let { assertEquals(1, it) }
            stage.writeText("manifest", "v1")
        }

        assertEquals(Ok(WriteWay.Renamed), placed.assertSuccess().way())
        heldOpenCount(root / "pkg")?.let { assertEquals(0, it) }
    }

    @Test
    fun `an abandoned stage holds its folder no more`() {
        if (!locksHere) return println(NO_LOCKS)
        var stageRoot: Path? = null
        val abandoned = writer.createDirectoryAtomically("pkg") { stage ->
            stageRoot = stage.root
            Err(FileError.NotFound(stage.root))
        }

        assertEquals(Ok(Err(FileError.NotFound(checkNotNull(stageRoot)))), abandoned)
        heldOpenCount(checkNotNull(stageRoot))?.let { assertEquals(0, it) }
    }

    @Test
    fun `a reader from a path holds its root until it is closed`() {
        val reader = rootPath.reader().assertSuccess()
        heldOpenCount(root)?.let { assertEquals(2, it) }

        reader.close()

        heldOpenCount(root)?.let { assertEquals(1, it) }
        assertEquals(Err(FileError.Closed(root)), reader.list())
    }

    @Test
    fun `closing a writer reader view leaves the writer open`() {
        writer.reader.close()

        assertEquals(Ok(emptyList()), writer.list())
        assertEquals(Ok(emptyList()), writer.reader.list())
    }

    @Test
    fun `a closed writer reader view is Closed`() {
        writer.close()

        assertEquals(closed, writer.reader.list())
    }

    @Test
    fun `a pin keys the folder it holds once that folder is gone from its path`() {
        val sub = (rootPath / "sub").also { createDirectoriesRaw(it) }.realPath().assertSuccess()
        val before = sub.fileKey()

        if (!rootsHeldOpen) return println(NO_ROOT_HELD)
        pinFolder(sub).use { pin ->
            fileCalls.delete(sub, mustExist = true)
            createDirectoriesRaw(sub)

            assertEquals(before, pin.key)
            assertNotEquals(sub.fileKey(), pin.key)
        }
    }

    @Test
    fun `a writer is not made on a root swapped between reading its key and holding it`() {
        val swapped = swapBeforePin(rootPath) { rootPath.writer().flatMap { it.use { made -> made.writeNotes() } } }

        assertEquals(Err(FileError.FolderReplaced(root)), swapped)
        assertEquals(emptyMap(), rootPath.tree())
    }

    @Test
    fun `a child writer is not made on a folder swapped between reading its key and holding it`() {
        val sub = (rootPath / "sub").also { createDirectoriesRaw(it) }
        // Where no folder is held, the swap shows only once the child writer is used.
        if (!rootsHeldOpen) return println(NO_ROOT_HELD)

        val swapped = swapBeforePin(sub) { writer.writer("sub").flatMap { it.use { made -> made.writeNotes() } } }

        assertEquals(Err(FileError.FolderReplaced(root)), swapped)
        assertEquals(emptyMap(), sub.tree())
    }

    /** [make] with the folder at [path] moved away and a new one made there once a writer has read its key. */
    @OptIn(ExperimentalAtomicApi::class)
    private fun <T> swapBeforePin(
        path: Path,
        make: () -> T,
    ): T {
        val real = path.realPath().assertSuccess()
        testBeforePin.store { held ->
            if (held != real) return@store
            testBeforePin.store(null)
            fileCalls.move(path, dir / "held")
            createDirectoriesRaw(path)
        }
        return try {
            make()
        } finally {
            testBeforePin.store(null)
        }
    }

    private fun Writer.writeNotes() = writeText("notes.txt", "new")

    @Test
    fun `a writer works in a root it may write and enter but not list`() {
        if (!chmodHere) return println(NO_CHMOD)
        // Apple has no O_PATH, so it cannot even hold a folder it may not read.
        val untestable = { rootPath.list() is Result.Success || !pinOpens(root) }
        rootPath.withMode(0b011_000_000, stillWorks = untestable) {
            rootPath.writer().assertSuccess().use {
                assertEquals(Ok(WriteWay.Renamed), it.writeText("notes.txt", "new").way())
                assertEquals(Err(FileError.Inaccessible(root, SystemCause.Denied, null)), it.list())
            }
            rootPath.chmod(0b111_000_000).assertSuccess()
            assertEquals("new", (rootPath / "notes.txt").readRaw())
        }
    }
}

/** Whether a writer's hold on the folder at [path] opens. */
private fun pinOpens(path: Path): Boolean = try {
    pinFolder(path).close()
    true
} catch (_: Exception) {
    false
}

private fun noLockHere(path: Path): FileError.Unsupported = FileError.Unsupported(path, NativeUnavailable.FfiDenied)
