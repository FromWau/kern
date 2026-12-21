package com.fromwau.kern.fs

import com.fromwau.kern.path.OsString
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.result.assertSuccess
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.time.Duration
import com.fromwau.kern.path.Path

class StagedFoldersTest {
    private val dir = newTempDir()
    private val links = TestLinks()

    @AfterTest
    fun cleanUp() {
        links.removeAll()
        dir.deleteTree()
    }

    @Test
    fun `a built folder appears whole at its path and leaves no stage`() {
        if (!locksHere) return println(NO_LOCKS)
        val target = dir / "pkg"

        val built = target.createDirectoryAtomically { stage ->
            (stage / "a.txt").writeRaw("a")
            (stage / "sub").createDirectories().assertSuccess()
            42
        }

        assertEquals(Ok(42), built)
        assertEquals("a", (target / "a.txt").readRaw())
        assertEquals(Ok(FileType.Directory), (target / "sub").fileType())
        assertEquals(listOf(target), fileCalls.list(dir))
    }

    @OptIn(ExperimentalAtomicApi::class)
    @Test
    fun `a stage that cannot be held once made is WriteFailed at it and leaves neither it nor its claim`() {
        if (!locksHere) return println(NO_LOCKS)
        val root = dir.realPath().assertSuccess()
        var stage: Path? = null
        testBeforePin.store { held ->
            if (!held.nameOrEmpty().endsWithText(STAGE_SUFFIX)) return@store
            stage = held
            throw IllegalStateException("not held")
        }

        val made = try {
            root.writer().assertSuccess().use { it.createDirectoryAtomically("pkg") { } }
        } finally {
            testBeforePin.store(null)
        }

        val failedAt = FailedAt.Temp(assertNotNull(stage))
        assertEquals(Err(FileError.WriteFailed(root / "pkg", SystemCause.Other, null, failedAt)), made)
        assertEquals(emptyList(), fileCalls.list(dir))
    }

    @Test
    fun `a folder that exists is AlreadyExists and build never runs`() {
        if (!locksHere) return println(NO_LOCKS)
        val target = dir / "pkg"
        createDirectoriesRaw(target)
        var ran = false

        val exists = Err(FileError.AlreadyExists(target, FileType.Directory))
        assertEquals(exists, target.createDirectoryAtomically { ran = true })

        assertFalse(ran)
        assertEquals(listOf(target), fileCalls.list(dir))
    }

    @Test
    fun `a file or a dangling link at the path is AlreadyExists too`() {
        if (!locksHere) return println(NO_LOCKS)
        val file = (dir / "file").writeRaw("f")
        val link = links.make(dir / "link", dir / "missing")

        assertEquals(Err(FileError.AlreadyExists(file, FileType.Regular)), file.createDirectoryAtomically { })
        assertEquals(Err(FileError.AlreadyExists(link, FileType.Symlink)), link.createDirectoryAtomically { })
    }

    @Test
    fun `a folder that appears while build runs is AlreadyExists and the stage is removed`() {
        if (!locksHere) return println(NO_LOCKS)
        val target = dir / "pkg"

        val built = target.createDirectoryAtomically { stage ->
            (stage / "a.txt").writeRaw("mine")
            createDirectoriesRaw(target)
        }

        assertEquals(Err(FileError.AlreadyExists(target, FileType.Directory)), built)
        assertEquals(emptyList(), fileCalls.list(target))
        assertEquals(listOf(target), fileCalls.list(dir))
    }

    @Test
    fun `a folder with files made between the check of a writer and its rename is AlreadyExists and kept`() {
        if (!locksHere) return println(NO_LOCKS)
        val writer = dir.writer().assertSuccess()
        val target = dir / "pkg"
        val stage = writer.makeStage(OsString("pkg")).assertSuccess()
        (stage.writer.root / "a.txt").writeRaw("mine")

        val theirs = {
            createDirectoriesRaw(target)
            (target / "b.txt").writeRaw("theirs")
        }

        val placed = try {
            writer.placeStage(OsString("pkg"), stage, afterCheck = { val _ = theirs() })
        } finally {
            writer.removeStage(stage)
        }

        assertEquals(Err(FileError.AlreadyExists(dir.realPath().assertSuccess() / "pkg", FileType.Directory)), placed)
        assertEquals(mapOf("b.txt" to "theirs"), target.tree())
        writer.close()
    }

    @Test
    fun `a stage is renamed into place with its writer closed so no folder it held stops the rename`() {
        if (!locksHere) return println(NO_LOCKS)
        var listedAtRename: Any? = null
        var heldOpenAtRename: Int? = null

        val placed = dir.writer().assertSuccess().use { writer ->
            val stage = writer.makeStage(OsString("pkg")).assertSuccess()
            try {
                writer.placeStage(OsString("pkg"), stage, afterCheck = {
                    listedAtRename = stage.writer.reader.list()
                    heldOpenAtRename = heldOpenCount(stage.writer.root)
                })
            } finally {
                writer.removeStage(stage)
            }
        }

        assertEquals(Ok(Unit), placed)
        // A stage's writer names its folder as placed.
        assertEquals(Err(FileError.Closed(dir.realPath().assertSuccess() / "pkg")), listedAtRename)
        heldOpenAtRename?.let { assertEquals(0, it) }
    }

    @Test
    fun `what build throws is rethrown and the stage is removed`() {
        if (!locksHere) return println(NO_LOCKS)
        val target = dir / "pkg"

        assertFailsWith<IllegalStateException> {
            target.createDirectoryAtomically { stage ->
                (stage / "a.txt").writeRaw("a")
                error("cut short")
            }
        }

        assertEquals(emptyList(), fileCalls.list(dir))
    }

    private fun buildThenReturn(target: Path): String {
        val _ = target.createDirectoryAtomically { stage ->
            (stage / "a.txt").writeRaw("a")
            return "left early"
        }
        return "built"
    }

    @Test
    fun `a return out of build removes the stage`() {
        if (!locksHere) return println(NO_LOCKS)
        assertEquals("left early", buildThenReturn(dir / "pkg"))

        assertEquals(emptyList(), fileCalls.list(dir))
    }

    @Test
    fun `a labeled return of an Err from build places nothing and answers that Err`() {
        if (!locksHere) return println(NO_LOCKS)
        val target = dir / "pkg"
        val failure = Err(FileError.NotFound(dir / "missing"))

        val built = target.createDirectoryAtomically { stage ->
            (stage / "a.txt").writeRaw("a")
            return@createDirectoryAtomically failure
        }

        assertEquals(Ok(failure), built)
        assertEquals(emptyList(), fileCalls.list(dir))
    }

    @Test
    fun `an Ok from build puts the folder in place`() {
        if (!locksHere) return println(NO_LOCKS)
        val target = dir / "pkg"

        val built = target.createDirectoryAtomically { stage ->
            (stage / "a.txt").writeRaw("a")
            return@createDirectoryAtomically Ok("done")
        }

        assertEquals(Ok(Ok("done")), built)
        assertEquals("a", (target / "a.txt").readRaw())
        assertEquals(listOf(target), fileCalls.list(dir))
    }

    @Test
    fun `a labeled return of a plain value from build is its answer and puts the folder in place`() {
        if (!locksHere) return println(NO_LOCKS)
        val target = dir / "pkg"

        val built = target.createDirectoryAtomically { stage ->
            (stage / "a.txt").writeRaw("a")
            return@createDirectoryAtomically "left early"
        }

        assertEquals(Ok("left early"), built)
        assertEquals("a", (target / "a.txt").readRaw())
        assertEquals(listOf(target), fileCalls.list(dir))
    }

    @Test
    fun `a name whose stage claim would pass 255 bytes is NameTooLong for the stage`() {
        if (!locksHere) return println(NO_LOCKS)
        val fits = dir / "f".repeat(212)
        val target = dir / "x".repeat(213)

        assertEquals(Ok(Unit), fits.createDirectoryAtomically { })
        assertEquals(Err(FileError.NameTooLong(target, LongName.Stage, 256)), target.createDirectoryAtomically { })
        assertEquals(listOf(fits), fileCalls.list(dir))
    }

    @Test
    fun `a stage left by a killed build is a StagedFolder that a writer discards whole`() {
        if (!locksHere) return println(NO_LOCKS)
        val stage = dir / ".pkg.$A_WRITE_ID.dir"
        createDirectoriesRaw(stage / "sub")
        (stage / "sub" / "a.txt").writeRaw("a")
        val expected = Leftover.StagedFolder(file = dir / "pkg", copy = stage, startedAt = A_WRITE_START)

        assertEquals(Ok(LeftoverScan(listOf(expected), emptyList(), emptyList(), emptyList())), dir.leftoversIn())
        assertEquals(Ok(listOf<Leftover>(expected)), (dir / "pkg").leftovers())
        assertEquals(Ok(Unit), dir.writer().assertSuccess().use { it.discard(expected) })
        assertEquals(emptyList(), fileCalls.list(dir))
        assertEquals(Err(FileError.NotFound(stage)), dir.writer().assertSuccess().use { it.discard(expected) })
    }

    @Test
    fun `discarding the stage of a build still running is LockBusy and the stage keeps its files`() {
        if (!locksHere) return println(NO_LOCKS)
        val target = dir / "pkg"

        val built = target.createDirectoryAtomically { stage ->
            (stage / "a.txt").writeRaw("a")
            val leftover = dir.leftoversIn().assertSuccess().found.single()
            val claim = dir / "${stage.nameOrEmpty().toString().removeSuffix(".dir")}.lock"

            val discarded = dir.writer().assertSuccess().use { it.discard(leftover) }

            assertEquals(Err(FileError.LockBusy(claim, currentProcessIdOrNull(), Duration.ZERO)), discarded)
            assertEquals("a", (stage / "a.txt").readRaw())
        }

        assertEquals(Ok(Unit), built)
        assertEquals("a", (target / "a.txt").readRaw())
        assertEquals(listOf(target), fileCalls.list(dir))
    }

    @Test
    fun `a stage and its claim left by a killed build are one StagedFolder that a writer discards both of`() {
        if (!locksHere) return println(NO_LOCKS)
        val stage = dir / ".pkg.$A_WRITE_ID.dir"
        createDirectoriesRaw(stage)
        (stage / "a.txt").writeRaw("a")
        (dir / ".pkg.$A_WRITE_ID.lock").writeRaw("")
        val expected = Leftover.StagedFolder(file = dir / "pkg", copy = stage, startedAt = A_WRITE_START)

        assertEquals(Ok(LeftoverScan(listOf(expected), emptyList(), emptyList(), emptyList())), dir.leftoversIn())
        assertEquals(Ok(Unit), dir.writer().assertSuccess().use { it.discard(expected) })
        assertEquals(emptyList(), fileCalls.list(dir))
    }

    @Test
    fun `a scan with unlimited depth lists a stage once and does not look inside it`() {
        val stage = dir / ".pkg.$A_WRITE_ID.dir"
        createDirectoriesRaw(stage)
        (stage / ".a.txt.$A_WRITE_ID.tmp").writeRaw("a")
        val staged = Leftover.StagedFolder(file = dir / "pkg", copy = stage, startedAt = A_WRITE_START)

        assertEquals(listOf<Leftover>(staged), dir.leftoversIn(depth = Int.MAX_VALUE).assertSuccess().found)
    }

    @Test
    fun `a link named like a stage is listed as a StagedFolder and a writer discards only the link`() {
        if (!locksHere) return println(NO_LOCKS)
        val outside = dir / "outside"
        createDirectoriesRaw(outside)
        (outside / "x.txt").writeRaw("x")
        val scanned = dir / "scanned"
        createDirectoriesRaw(scanned)
        val link = links.make(scanned / ".pkg.$A_WRITE_ID.dir", outside)
        val expected = Leftover.StagedFolder(file = scanned / "pkg", copy = link, startedAt = A_WRITE_START)

        assertEquals(listOf<Leftover>(expected), scanned.leftoversIn().assertSuccess().found)
        assertEquals(Ok(Unit), scanned.writer().assertSuccess().use { it.discard(expected) })
        assertEquals(emptyList(), fileCalls.list(scanned))
        assertEquals("x", (outside / "x.txt").readRaw())
    }
}
