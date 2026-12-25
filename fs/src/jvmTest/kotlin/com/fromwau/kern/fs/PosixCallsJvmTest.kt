package com.fromwau.kern.fs

import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.host.hostOs
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.test.support.javaCommand
import java.nio.file.Files
import java.nio.file.Path as NioPath
import java.nio.file.Paths
import java.nio.file.attribute.FileTime
import java.nio.file.attribute.PosixFilePermissions
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.io.path.createDirectories
import kotlin.io.path.createDirectory
import kotlin.io.path.createSymbolicLinkPointingTo
import kotlin.io.path.div
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.setLastModifiedTime
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.time.TimeSource
import kotlinx.io.Buffer
import kotlinx.io.buffered
import kotlinx.io.readByteArray

/** The C library's calls on the system this JVM runs on, checked against java.nio, which also makes the files. */
@OptIn(ExperimentalAtomicApi::class)
class PosixCallsJvmTest {
    private val calls: PosixCalls = if (hostOs is HostOs.Apple) MacPosixCalls() else LinuxPosixCalls()
    private val dir = Files.createTempDirectory("kern-posix-calls").toRealPath()

    @AfterTest
    fun cleanUp() {
        testPathsRefused.store(false)
        val _ = dir.toFile().deleteRecursively()
    }

    private fun NioPath.kern(): Path = Path(toString())

    private fun <T> openIn(
        folder: NioPath,
        look: (OpenFolder) -> T,
    ): T {
        val opened = calls.openFolder(folder.kern(), followLast = false, toList = true)
        return opened.use(look)
    }

    @Test
    fun `a status holds what java nio reads`() {
        val file = (dir / "file").apply { writeText("twelve bytes") }
        val other = (dir / "other").apply { createLinkTo(file) }
        file.setLastModifiedTime(FileTime.fromMillis(1_234_567_890_123))
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-r-----"))

        val info = calls.infoAt(file.kern(), followLinks = true)

        assertEquals(FileType.Regular, info.type)
        assertEquals(12L, info.size)
        assertEquals(Instant.fromEpochMilliseconds(1_234_567_890_123), info.modifiedAt)
        assertEquals(Permissions(0b110_100_000), info.permissions)
        assertEquals(true, info.ownedByMe)
        assertEquals(2, info.links)
        val status = calls.statusOf(file.kern(), followLinks = true)
        assertEquals(status.key, calls.statusOf(other.kern(), followLinks = true).key)
        assertEquals((Files.getAttribute(file, "unix:ino") as Long), status.key.inode)
        assertEquals((Files.getAttribute(file, "unix:uid") as Int).toLong(), status.user)
    }

    private fun NioPath.createLinkTo(target: NioPath) {
        val _ = Files.createLink(this, target)
    }

    @Test
    fun `a link is itself or what it leads to as asked and holds its target as written`() {
        (dir / "folder").createDirectory()
        val link = (dir / "link").createSymbolicLinkPointingTo(Paths.get("folder")).kern()

        assertEquals(FileType.Symlink, calls.statusOf(link, followLinks = false).type)
        assertEquals(FileType.Directory, calls.statusOf(link, followLinks = true).type)
        assertEquals(OsString("folder"), calls.linkTargetAt(link))
    }

    @Test
    fun `a failure has the cause its errno stands for`() {
        val file = (dir / "file").apply { writeText("a") }.kern()
        val loop = (dir / "loop").createSymbolicLinkPointingTo(Paths.get("loop")).kern()

        fun causeOf(call: () -> Any): SystemCause = assertFailsWith<OsCallFailure> { call() }.ioCause

        assertEquals(SystemCause.NotFound, causeOf { calls.infoAt(Path("$dir/missing"), followLinks = true) })
        assertEquals(SystemCause.Loop, causeOf { calls.infoAt(loop, followLinks = true) })
        assertEquals(SystemCause.InvalidInput, causeOf { calls.linkTargetAt(file) })
        val longName = Path("$dir/${"n".repeat(300)}")
        assertEquals(SystemCause.NameTooLong, causeOf { calls.infoAt(longName, followLinks = true) })
    }

    @Test
    fun `a folder held open lists its names each time it is asked`() {
        // More than one buffer of names holds.
        val names = (1..400).map { "a name of some length, number $it" }.toSet()
        for (name in names) (dir / name).writeText("")

        openIn(dir) { folder ->
            assertEquals(names, folder.list().map { it.toString() }.toSet())
            assertEquals(names.size, folder.list().size)
        }
    }

    @Test
    fun `a folder held open is looked into wherever it was moved and says where it is`() {
        val before = (dir / "before").createDirectory()
        (before / "file").writeText("abc")
        val after = dir / "after"

        openIn(before) { folder ->
            Files.move(before, after)

            assertEquals(3L, folder.statusOf(OsString("file")).info.size)
            assertEquals(after.kern().toString(), folder.placeOrNull().toString().removePrefix("/System/Volumes/Data"))
        }
    }

    @Test
    fun `a path followed by its folders leads where the system leads it`() {
        (dir / "a" / "b").createDirectories()
        (dir / "a" / "file").writeText("in a")
        val targets = mapOf(
            "relative" to "a/b",
            "absolute" to "$dir/a/file",
            "climbs" to "relative/../file",
            "dangling" to "missing/x",
            "round" to "round2",
            "round2" to "round",
        )
        for ((val link = key, val target = value) in targets) {
            (dir / link).createSymbolicLinkPointingTo(Paths.get(target))
        }

        fun outcomes(): List<Any> = targets.keys.map { link ->
            when (val looked = calls.lookUp((dir / link).kern(), followLinks = true)) {
                is Answer.Given -> looked.value.key
                is Answer.Failed -> looked.errno
            }
        }
        val bySystem = outcomes()
        testPathsRefused.store(true)

        assertEquals(bySystem, outcomes())
        assertNotEquals(bySystem.first(), bySystem.last())
    }

    @Test
    fun `a closed descriptor answers no status and no names`() {
        val opened = calls.openAt(calls.workingDirectory, dir.kern().toOsString(), calls.listOpen)
        assertTrue(opened >= 0)
        calls.close(opened)

        assertNull(calls.statusOf(opened).orNull())
        assertNull(calls.namesIn(opened).orNull())
    }

    @Test
    fun `a folder held open makes renames links and removes what is in it by name`() {
        val folder = calls.openAt(calls.workingDirectory, dir.kern().toOsString(), calls.traversalOpen)
        assertTrue(folder >= 0)
        try {
            assertEquals(0, calls.makeFolderAt(folder, OsString("made"), 0b111_000_000))
            assertEquals(PosixFilePermissions.fromString("rwx------"), Files.getPosixFilePermissions(dir / "made"))
            assertEquals(0, calls.symlinkAt(OsString("made/"), folder, OsString("link")))
            assertEquals(OsString("made/"), calls.linkTargetAt((dir / "link").kern()))

            assertEquals(0, calls.renameAt(folder, OsString("link"), folder, OsString("moved")))
            assertEquals(setOf("made", "moved"), names())

            assertEquals(0, calls.removeAt(folder, OsString("moved"), isFolder = false))
            assertEquals(0, calls.removeAt(folder, OsString("made"), isFolder = true))
            assertEquals(emptySet(), names())
            val missing = calls.failureOrNull(calls.removeAt(folder, OsString("made"), isFolder = true), dir.kern())
            assertEquals(SystemCause.NotFound, missing?.ioCause)
        } finally {
            calls.close(folder)
        }
    }

    private fun names(): Set<String> = calls.namesAt(dir.kern()).map { it.toString() }.toSet()

    @Test
    fun `a rename that must not replace leaves a taken target as it is`() {
        (dir / "from").writeText("from")
        (dir / "taken").writeText("taken")

        fun renamed(to: String): NoReplaceRename = calls.renameNoReplaceAt(
            folder = calls.workingDirectory,
            from = (dir / "from").kern().toOsString(),
            to = (dir / to).kern().toOsString(),
            about = dir.kern(),
        )

        assertEquals(NoReplaceRename.TargetTaken, renamed("taken"))
        assertEquals("taken", (dir / "taken").readText())
        assertEquals(NoReplaceRename.Renamed, renamed("free"))
        assertEquals(setOf("free", "taken"), names())
    }

    @Test
    fun `a folder held to delete lists and removes and refuses a link in its place`() {
        (dir / "tree" / "sub").createDirectories()
        (dir / "tree" / "sub" / "file").writeText("a")
        val link = (dir / "link").createSymbolicLinkPointingTo(Paths.get("tree")).kern()

        calls.holdFolder((dir / "tree").kern()).use { tree ->
            assertEquals(listOf(OsString("sub")), tree.list())
            tree.child(OsString("sub")).use { it.remove(OsString("file"), folder = false) }
            tree.remove(OsString("sub"), folder = true)
            assertEquals(emptyList(), tree.list())
        }
        val _ = assertFailsWith<LevelMoved> { calls.holdFolder(link) }
        val _ = assertFailsWith<LevelMoved> { calls.pinFolder(link) }
        assertEquals(setOf("tree"), calls.namesAt(dir.kern()).map { it.toString() }.toSet() - "link")
        assertEquals(emptyList(), calls.namesAt(link))
    }

    @Test
    fun `a file is written read and given its mode time and name through the folder it is in`() {
        val content = ByteArray(200_000) { (it % 251).toByte() }
        val time = Instant.fromEpochSeconds(1_234_567_890, 123_456_000)

        calls.openLevel(dir.kern()).use { level ->
            level.createHeldFile(OsString("new"), permissions = 0b110_100_000, NEW_FILE_MODE).use { file ->
                file.sink().use { it.write(Buffer().apply { write(content) }, content.size.toLong()) }
                assertContentEquals(content, file.source().buffered().use { it.readByteArray() })
                file.setModifiedTime(time)
                file.sync()
                file.moveTo((dir / "kept").kern())
                file.keepForReading()
                assertEquals(time, file.info().modifiedAt)
            }

            assertEquals(listOf(OsString("kept")), level.list())
            assertEquals(null, level.sync())
            level.checkWritable(OsString("kept"))
            assertContentEquals(content, level.openSource(OsString("kept"), false).buffered().use { it.readByteArray() })
            level.openSink(OsString("kept"), append = false, permissions = null, NEW_FILE_MODE).close()
        }

        assertEquals("rw-r-----", PosixFilePermissions.toString(Files.getPosixFilePermissions(dir / "kept")))
        assertEquals("", (dir / "kept").readText())
    }

    @Test
    fun `an open refuses a link and anything but a regular file`() {
        (dir / "file").writeText("a")
        (dir / "folder").createDirectory()
        val _ = (dir / "link").createSymbolicLinkPointingTo(Paths.get("file"))

        calls.openLevel(dir.kern()).use { level ->
            val folder = assertFailsWith<NotRegularFileFailure> { level.openSource(OsString("folder"), false) }
            assertEquals(FileType.Directory, folder.type)
            val link = assertFailsWith<OsCallFailure> { level.openSource(OsString("link"), false) }
            assertEquals(SystemCause.Loop, link.ioCause)
        }
        val _ = assertFailsWith<LevelMoved> { calls.openLevel((dir / "file").kern()) }
    }

    @Test
    fun `a file appended to grows and tells whether its path still leads to it`() {
        val path = (dir / "app.log").apply { writeText("one") }.kern()
        val target = WriteTarget(path, followLinks = true)

        calls.opening(path, target).openAppend(permissions = null, NEW_FILE_MODE).assertSuccess().use { file ->
            assertEquals(Ok(Unit), file.append(" two".encodeToByteArray()))
            assertEquals(Ok('o'.code.toByte()), file.lastByte())
            assertEquals(Ok(AppendState.Same), file.state())
            Files.move(dir / "app.log", dir / "old.log")
            assertEquals(Ok(AppendState.Moved), file.state())
            Files.delete(dir / "old.log")
            assertEquals(Ok(AppendState.Deleted), file.state())
            assertEquals(Ok(Unit), file.finish())
        }
    }

    @Test
    fun `a lock held by another process is refused and names it`() {
        val path = (dir / "lock").kern()
        val target = WriteTarget(path, followLinks = true)
        val mine = assertIs<OsLock.Held>(calls.opening(path, target).tryLock(permissions = null, NEW_FILE_MODE))
        mine.release()

        val marker = dir / "held"
        val command = javaCommand(ForeignLockHolder::class, "$path", "$marker", "${1.minutes.inWholeMilliseconds}")
        val holder = ProcessBuilder(command).redirectErrorStream(true).start()
        try {
            val deadline = TimeSource.Monotonic.markNow() + 30.seconds
            while (!marker.exists()) {
                check(holder.isAlive && deadline.hasNotPassedNow()) { "the lock holder never held the lock" }
                Thread.sleep(20)
            }
            val busy = assertIs<OsLock.Busy>(calls.opening(path, target).tryLock(permissions = null, NEW_FILE_MODE))
            assertEquals(holder.pid(), busy.holderPid)
        } finally {
            val _ = holder.destroyForcibly().waitFor()
        }
    }
}
