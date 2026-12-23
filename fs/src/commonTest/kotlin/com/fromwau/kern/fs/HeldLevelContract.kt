package com.fromwau.kern.fs

import com.fromwau.kern.fs.test.chmod
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertError
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.result.flatMap
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlinx.io.buffered
import kotlinx.io.readString
import kotlinx.io.writeString

/**
 * What a [Level] does once another program put a link to the folder [victim] at its path: every call acts in the
 * folder that was opened. Run on each target that holds a writer's folders open.
 */
abstract class HeldLevelContract {
    private val dir = newTempDir()
    private val sub = dir / "root" / "sub"
    private val moved = dir / "moved"
    private val victim = dir / "victim"
    private val time = Instant.fromEpochSeconds(1_000_000_000)

    private val f = OsString("f")
    private val made = OsString("made")

    /** Every entry of [victim] with its permissions and time, as a call that never reached it leaves them. */
    private var untouched = emptyMap<String, List<Any?>>()

    @BeforeTest
    fun makeFolders() {
        for (folder in listOf(sub, victim)) {
            createDirectoriesRaw(folder / "empty")
            createDirectoriesRaw(folder / "full")
            (folder / "full" / "g").writeRaw("g")
            (folder / "f").writeRaw("f")
            (folder / "gone").writeRaw("gone")
            (folder / "link").createSymlink(Path("f")).assertSuccess()
        }
        untouched = victim.described()
    }

    @AfterTest
    fun cleanUp() {
        dir.deleteTree()
    }

    private fun Path.described(): Map<String, List<Any?>> = tree().mapValues { (val name = key, val content = value) ->
        val info = ownFileInfoAt(this / name)
        listOf(content, info.permissions, info.modifiedAt)
    }

    private fun held(): Level = openLevel(sub.realPath().assertSuccess())

    private fun swapForLink() {
        fileCalls.move(sub, moved)
        sub.createSymlink(victim).assertSuccess()
    }

    /** Runs [act] on [sub], opened before it was swapped for a link to [victim], and checks [victim] is as it was. */
    private fun whenSwapped(act: (Level) -> Unit) {
        held().use { level ->
            swapForLink()
            act(level)
        }
        assertEquals(untouched, victim.described())
    }

    @Test
    fun `a file is removed from the folder that was opened`() = whenSwapped { level ->
        level.remove(f, folder = false)
        level.delete(OsString("gone"))
        level.remove(OsString("link"), folder = false)

        assertEquals(setOf("empty", "full", "full/g"), moved.tree().keys)
    }

    @Test
    fun `an empty folder is removed from the folder that was opened`() = whenSwapped { level ->
        level.remove(OsString("empty"), folder = true)

        assertFalse("empty" in moved.tree())
    }

    @Test
    fun `a folder below is opened and listed in the folder that was opened`() = whenSwapped { level ->
        (moved / "only").writeRaw("here")
        assertTrue(OsString("only") in level.list())

        level.child(OsString("full")).use {
            it.remove(OsString("g"), folder = false)
            assertEquals(emptyList(), it.list())
        }

        assertEquals(emptyMap(), (moved / "full").tree())
    }

    @Test
    fun `what is at a name is looked up in the folder that was opened`() = whenSwapped { level ->
        fileCalls.delete(moved / "f", mustExist = true)
        (moved / "gone").writeRaw("longer than it was")

        assertEquals(null, level.typeOf(f))
        assertTrue(level.isGone(f))
        assertEquals("longer than it was".length.toLong(), level.infoOf(OsString("gone")).size)
        assertEquals(moved.fileKey(), level.key())
        assertEquals(OsString("f"), level.readLinkTarget(OsString("link")))
    }

    @Test
    fun `a file is made filled and renamed in the folder that was opened`() = whenSwapped { level ->
        level.createHeldFile(OsString("temp"), permissions = 0b110_000_000).use { file ->
            file.sink().buffered().use { it.writeString("new") }
            file.setPermissions(0b110_100_000)
            file.setModifiedTime(time)
            file.sync()
            file.keepForReading()
            file.moveTo(level.pathOf(f))
            assertEquals(0b110_100_000, file.permissionBits())
            assertEquals(time, file.info().modifiedAt)
        }
        assertEquals(null, level.sync())

        assertEquals("new", (moved / "f").readRaw())
        assertFalse("temp" in moved.tree())
    }

    @Test
    fun `a file is written in place and backed up in the folder that was opened`() = whenSwapped { level ->
        level.checkWritable(f)
        level.backUp(f, OsString("backup"), ownerOnly = false).close()
        val sink = level.openSink(f, append = false)
        sink.setPermissions(0b110_000_000)
        sink.buffered().use { it.writeString("in place") }
        level.rename(OsString("gone"), made)
        assertTrue(level.copyGroup(f, made))
        assertEquals(0b110_000_000, level.permissionBits(f))

        val tree = moved.tree()
        assertEquals(listOf("in place", "f", "gone"), listOf(tree["f"], tree["backup"], tree["made"]))
    }

    @Test
    fun `a folder and a link are made and moved in the folder that was opened`() = whenSwapped { level ->
        assertTrue(level.makeFolder(made, FOLDER_MODE))
        level.createLink(OsString("made-link"), Path("f"))
        level.child(made).use { level.move(f, it, OsString("inner")) }

        assertEquals("f", (moved / "made" / "inner").readRaw())
        assertEquals("-> f", moved.tree()["made-link"])
    }

    @Test
    fun `a file is opened for reading in the folder that was opened`() {
        (sub / "f").writeRaw("held")

        whenSwapped { level -> level.openSource(f).use { assertEquals(4L, it.info().size) } }
    }

    @Test
    fun `an append goes to the file in the folder that was opened`() = whenSwapped { level ->
        level.openAppend(f, null, NEW_FILE_MODE).flatMap { file -> file.use { it.append("!".encodeToByteArray()) } }
            .assertSuccess()
        level.openAppend(made, 0b110_000_000, NEW_FILE_MODE).assertSuccess().close()

        assertEquals("f!", (moved / "f").readRaw())
        assertEquals("", (moved / "made").readRaw())
    }

    @Test
    fun `a lock is taken on the file in the folder that was opened`() = whenSwapped { level ->
        val lock = assertIs<OsLock.Held>(level.tryLock(made, permissions = 0b110_000_000, NEW_FILE_MODE))
        assertEquals((moved / "made").fileKey(), lock.key)
        assertEquals(lock.key, checkNotNull(lock.keyNow)())
        lock.release()
    }

    @Test
    fun `a link put at a name is neither appended to nor locked through`() = held().use { level ->
        val _ = level.openAppend(OsString("link"), null, NEW_FILE_MODE).assertError<FileError.WriteFailed>()
        val _ = assertIs<OsLock.NotOpened>(level.tryLock(OsString("link"), null, NEW_FILE_MODE))
    }

    /** Moves what is at [name] in [sub] to `away` and puts a link to the file [f] in [victim] there. */
    private fun swapFileForLink(name: OsString) {
        fileCalls.move(sub / name, sub / "away")
        (sub / name).createSymlink(victim / f).assertSuccess()
    }

    @Test
    fun `a new file keeps its mode and time once its name is a link`() = held().use { level ->
        level.createHeldFile(made, permissions = 0b110_000_000).use { file ->
            swapFileForLink(made)
            file.sink().buffered().use { it.writeString("new") }
            file.setPermissions(0b110_100_000)
            file.setModifiedTime(time)

            assertEquals(0b110_100_000, file.permissionBits())
            assertEquals(time, file.info().modifiedAt)
            assertEquals("new", file.source().buffered().use { it.readString() })
        }

        assertEquals(untouched, victim.described())
        val away = ownFileInfoAt(sub / "away")
        assertEquals(0b110_100_000, away.permissions?.bits)
        assertEquals(time, away.modifiedAt)
    }

    @Test
    fun `a file written in place keeps its mode and time once its name is a link`() = held().use { level ->
        level.openSink(f, append = false, permissions = 0b110_000_000).use { sink ->
            swapFileForLink(f)
            sink.setPermissions(0b110_100_000)
            sink.setModifiedTime(time)

            assertEquals(0b110_100_000, sink.permissionBits())
            assertEquals(time, sink.info().modifiedAt)
        }

        assertEquals(untouched, victim.described())
        val away = ownFileInfoAt(sub / "away")
        assertEquals(0b110_100_000, away.permissions?.bits)
        assertEquals(time, away.modifiedAt)
    }

    @Test
    fun `a streamed write ends in the folder it began in`() {
        (dir / "root").writer().assertSuccess().use { writer ->
            writer.writeStreamed("sub/f") {
                it.write("new".encodeToByteArray()).assertSuccess()
                swapForLink()
            }.assertSuccess()
        }

        assertEquals(untouched, victim.described())
        assertEquals("new", (moved / "f").readRaw())
    }

    @Test
    fun `a folder reached through a link is not opened`() {
        val root = (dir / "root").realPath().assertSuccess()
        (root / "up").createSymlink(Path(".")).assertSuccess()
        (root / "out").createSymlink(Path("sub")).assertSuccess()

        for (path in listOf(root / "up" / "sub", root / "out", root / "none", root / "sub" / "f")) {
            val _ = assertFailsWith<LevelMoved>("$path") { openLevel(path).close() }
        }
        openLevel(root / "sub").use { assertEquals(sub.fileKey(), it.key()) }
    }

    @Test
    fun `a write whose root is replaced meanwhile is undone in the folder the root went to`() {
        val root = dir / "root"
        for (inPlace in listOf(false, true)) {
            for (name in listOf("sub/f", "new")) {
                val before = root.described()

                val written = root.writer().assertSuccess().use { writer ->
                    writer.writeStreamed(name, inPlace) {
                        it.write("new".encodeToByteArray()).assertSuccess()
                        fileCalls.move(root, moved)
                        createDirectoriesRaw(root)
                    }
                }

                val _ = written.assertError<FileError.FolderReplaced>()
                fileCalls.delete(root, mustExist = true)
                fileCalls.move(moved, root)
                assertEquals(before.mapValues { it.value.first() }, root.tree(), "$name, inPlace=$inPlace")
            }
        }
    }

    @Test
    fun `an in-place write is undone below a root that may no longer be searched`() {
        val root = dir / "root"
        val thrown = root.writer().assertSuccess().use { writer ->
            assertFailsWith<IllegalStateException> {
                writer.writeStreamed("sub/f", inPlace = true) {
                    it.write("new".encodeToByteArray()).assertSuccess()
                    root.chmod(0).assertSuccess()
                    error("caller failed")
                }
            }
        }
        root.chmod(0b111_101_101).assertSuccess()

        assertEquals(emptyList(), thrown.suppressedExceptions)
        assertEquals("f", (sub / "f").readRaw())
    }

    @Test
    fun `a failure names the entry by the path its folder was opened by`() {
        val real = sub.realPath().assertSuccess()
        held().use { level ->
            val calls = listOf(
                { level.remove(OsString("full"), folder = true) },
                { level.remove(OsString("none"), folder = false) },
                { val _ = level.infoOf(OsString("none")) },
                { level.openSource(OsString("none")).close() },
                { val _ = level.makeFolder(f, FOLDER_MODE) },
                { level.createLink(f, Path("x")) },
                { level.move(OsString("none"), level, made) },
                { throw assertIs<OsLock.NotOpened>(level.tryLock(OsString("full"), null, NEW_FILE_MODE)).failure },
            )
            for (call in calls) {
                val failure = assertIs<Exception>(runCatching(call).exceptionOrNull())
                assertTrue(real.toString() in failure.toString(), "$failure")
                assertFalse("/proc/" in failure.stackTraceToString(), failure.stackTraceToString())
            }
        }
    }

    @Test
    fun `a file outlives the folder it was opened in`() {
        val names = if (onlyUtf8NamesHere) listOf(f) else oddNames() + f
        val sources = held().use { level ->
            names.map { name ->
                (sub / name).writeRaw("f")
                level.openSource(name)
            }
        }
        val append = held().use { it.openAppend(f, null, NEW_FILE_MODE).assertSuccess() }

        assertEquals(names.map { 1L }, sources.map { it.info().size })
        sources.forEach {
            it.close()
            it.close()
        }
        assertEquals(Ok(AppendState.Same), append.state())
        append.append("!".encodeToByteArray()).assertSuccess()
        assertEquals(Ok('!'.code.toByte()), append.lastByte())
        append.finish().assertSuccess()
        assertEquals("f!", (sub / "f").readRaw())
    }
}
