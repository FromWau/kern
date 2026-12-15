package com.fromwau.kern.fs

import com.fromwau.kern.fs.test.chmod
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertSuccess
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import platform.posix.geteuid

class WriterModesLinuxTest {
    private val dir = newTempDir()

    @AfterTest
    fun cleanUp() = dir.deleteTree()

    @Test
    fun `a writer lists a folder it may read but not enter`() {
        // Root reads a folder whatever its mode, so the listing would pass without the reopen.
        if (geteuid() == 0u) return
        val folder = dir / "readable"
        createDirectoriesRaw(folder)
        (folder / "a").writeRaw("x")
        (folder / "b").writeRaw("x")
        folder.chmod(0b100_000_000).assertSuccess()

        val listed = try {
            dir.writer().assertSuccess().use { it.list("readable") }
        } finally {
            folder.chmod(0b111_000_000).assertSuccess()
        }

        assertEquals(Ok(osNames("readable/a", "readable/b")), listed)
    }

    @Test
    fun `a shared writer makes folders 755 and files 644 under a umask that lets the group write`() {
        val source = (dir / "source").writeRaw("copied")
        source.chmod(0b110_110_110).assertSuccess()

        withUmask(UMASK_002) {
            (dir / "made" / "deep").writer().assertSuccess().use { made ->
                made.writeText("a/b/f", "x").assertSuccess()
                made.writeText("run", "x", executable = true).assertSuccess()
                made.writeText("in-place", "x", inPlace = true).assertSuccess()
                made.copyFrom(source, "copy").assertSuccess()
                made.copyFrom(source, "kept", keepAttributes = true).assertSuccess()
                made.openAppend("log").assertSuccess().close()
                made.tryLock(".lock").assertSuccess().close()
                made.createDirectories("c/d").assertSuccess()
                made.writer("child").assertSuccess().close()
                made.createDirectoryAtomically("built") { it.writeText("f", "x").assertSuccess() }
            }
        }.assertSuccess()

        val root = dir / "made" / "deep"
        val folders = listOf(dir / "made", root, root / "a", root / "a" / "b", root / "c", root / "c" / "d")
        val files = listOf("a/b/f", "in-place", "copy", "kept", "log", ".lock", "built/f").map { Path(root, it) }
        assertEquals(
            (folders + root / "child" + root / "built").associateWith { 0b111_101_101 } +
                files.associateWith { 0b110_100_100 } +
                mapOf(root / "run" to 0b111_101_101),
            (folders + root / "child" + root / "built" + files + root / "run").associateWith { it.mode() },
        )
    }

    @Test
    fun `a shared writer's root and file pass a trusted read under a umask that lets the group write`() {
        val read = withUmask(UMASK_002) {
            (dir / "config").writer().assertSuccess().use { config ->
                config.writeText("app.toml", "a = 1").assertSuccess()
                (config.root / "app.toml").readText(trusted = true)
            }
        }

        assertEquals(Ok("a = 1"), read)
    }

    @Test
    fun `a write by rename keeps the mode of the file it replaces`() {
        val writer = dir.writer().assertSuccess()
        (dir / "shared.txt").writeRaw("old")
        (dir / "shared.txt").chmod(0b110_110_100).assertSuccess()

        withUmask(UMASK_002) { writer.writeText("shared.txt", "new") }.assertSuccess()
        writer.close()

        assertEquals(0b110_110_100, (dir / "shared.txt").mode())
    }

    @Test
    fun `a private writer makes folders 700 and files 600 under a umask that lets the group write`() {
        withUmask(UMASK_002) {
            (dir / "private").privateWriter().assertSuccess().use { private -> private.writeText("a/f", "x") }
        }.assertSuccess()

        assertEquals(
            mapOf(dir / "private" to 0b111_000_000, dir / "private" / "a" to 0b111_000_000),
            listOf(dir / "private", dir / "private" / "a").associateWith { it.mode() },
        )
        assertEquals(0b110_000_000, (dir / "private" / "a" / "f").mode())
    }
}
