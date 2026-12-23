package com.fromwau.kern.fs

import com.fromwau.kern.dirs.AppDirs
import com.fromwau.kern.dirs.BaseDirs
import com.fromwau.kern.env.MapVariables
import com.fromwau.kern.fs.test.chmod
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.result.errorOrNull
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

class PrivateWriterModesTest {
    private val dir = newTempDir()
    private val home = (dir / "home").also { createDirectoriesRaw(it) }
    private val shared = sharedFolderBits(dir / "probe")
    private val ownerOnly = 0b111_000_000

    @AfterTest
    fun cleanUp() {
        dir.deleteTree()
    }

    /** The app's folders under [home], with every XDG variable unset. */
    private fun app(): AppDirs = BaseDirs
        .fromXdg(MapVariables(mapOf("HOME" to home.toString())), accountHome = null)
        .assertSuccess()
        .forApp("app")
        .assertSuccess()

    @Test
    fun `a private writer makes its root 700 and the missing levels above it as a shared writer makes them`() {
        val root = home / ".local" / "share" / "app"

        root.privateWriter().assertSuccess().close()

        (home / ".local").assertPermissions(shared)
        (home / ".local" / "share").assertPermissions(shared)
        root.assertPermissions(ownerOnly)
    }

    @Test
    fun `a child private writer under a shared writer makes the levels on the way as its parent and its root 700`() {
        val data = (home / "data").writer().assertSuccess()

        data.privateWriter("accounts/alice/keys").assertSuccess().close()

        (home / "data" / "accounts").assertPermissions(shared)
        (home / "data" / "accounts" / "alice").assertPermissions(shared)
        (home / "data" / "accounts" / "alice" / "keys").assertPermissions(ownerOnly)
        data.close()
    }

    @Test
    fun `a child private writer makes the same modes as a private writer on that path`() {
        val child = (home / "child").writer().assertSuccess()
        val direct = home / "direct"
        createDirectoriesRaw(direct)

        child.privateWriter("accounts/alice/keys").assertSuccess().close()
        (direct / "accounts" / "alice" / "keys").privateWriter().assertSuccess().close()

        val levels = listOf("accounts", "accounts/alice", "accounts/alice/keys")
        assertEquals(
            levels.map { Path(direct, it).permissions().assertSuccess() },
            levels.map { Path(home / "child", it).permissions().assertSuccess() },
        )
        child.close()
    }

    @Test
    fun `a child private writer under a private writer makes every missing level 700`() {
        val secrets = (home / "secrets").privateWriter().assertSuccess()

        secrets.privateWriter("a/b").assertSuccess().close()

        (home / "secrets" / "a").assertPermissions(ownerOnly)
        (home / "secrets" / "a" / "b").assertPermissions(ownerOnly)
        secrets.close()
    }

    @Test
    fun `a child shared writer under a private writer makes every missing level 700 as its parent makes folders`() {
        val secrets = (home / "secrets").privateWriter().assertSuccess()

        val child = secrets.writer("a/b").assertSuccess()

        (home / "secrets" / "a").assertPermissions(ownerOnly)
        (home / "secrets" / "a" / "b").assertPermissions(ownerOnly)
        assertEquals(false, child.isPrivate)
        child.close()
        secrets.close()
    }

    @Test
    fun `a private writer makes each folder below its root 700`() {
        val writer = (home / "secrets").privateWriter().assertSuccess()

        writer.writeText("a/b/token", "t").assertSuccess()

        (home / "secrets" / "a").assertPermissions(ownerOnly)
        (home / "secrets" / "a" / "b").assertPermissions(ownerOnly)
        writer.close()
    }

    @Test
    fun `a private writer leaves a parent already there as it is`() {
        if (!chmodHere) return println(NO_CHMOD)
        val parent = (home / "parent").also { createDirectoriesRaw(it) }
        parent.chmod(0b111_101_000).assertSuccess()

        (parent / "app").privateWriter().assertSuccess().close()

        parent.assertPermissions(0b111_101_000)
        (parent / "app").assertPermissions(ownerOnly)
    }

    @Test
    fun `singleInstance in a fresh home makes the state levels above the app folder 755 and that folder 700`() {
        if (!locksHere) return println(NO_LOCKS)
        val app = app()

        app.singleInstance("mirror").assertSuccess().close()

        (home / ".local").assertPermissions(shared)
        (home / ".local" / "state").assertPermissions(shared)
        app.state.assertPermissions(ownerOnly)
    }

    @Test
    fun `withRunTemp makes the levels above the run folder 755`() {
        if (!locksHere) return println(NO_LOCKS)
        val app = BaseDirs.under(dir / "base").forApp("app").assertSuccess()

        app.withRunTemp { }.assertSuccess()

        (dir / "base").assertPermissions(shared)
        (dir / "base" / "tmp").assertPermissions(shared)
        (dir / "base" / "tmp" / "app").assertPermissions(shared)
    }

    @Test
    fun `withRunTemp makes the run folder 700`() {
        if (!locksHere) return println(NO_LOCKS)
        val app = BaseDirs.under(dir / "base").forApp("app").assertSuccess()

        app.withRunTemp { writer -> writer.root.assertPermissions(ownerOnly) }.assertSuccess()
    }

    @Test
    fun `writeBytesWith gives a new file and one it replaces by rename exactly the permissions asked for`() {
        val secrets = (home / "secrets").privateWriter().assertSuccess()
        val ownerReadRun = 0b101_000_000
        secrets.writeText("old", "before").assertSuccess()

        val made = secrets.writeBytesWith("new", "program".encodeToByteArray(), Permissions(ownerReadRun))
        val replaced = secrets.writeBytesWith("old", "after".encodeToByteArray(), Permissions(ownerReadRun))

        assertEquals(WriteWay.Renamed, made.assertSuccess().way)
        assertEquals(WriteWay.Renamed, replaced.assertSuccess().way)
        (home / "secrets" / "new").assertPermissions(ownerReadRun)
        (home / "secrets" / "old").assertPermissions(ownerReadRun)
        assertEquals("program", (home / "secrets" / "new").readRaw())
        assertEquals("after", (home / "secrets" / "old").readRaw())
        secrets.close()
    }

    @Test
    fun `openAppendOwnerOnly makes or narrows a file to 600 below a shared writer and puts a new one for a link`() {
        val writer = (home / "logs").writer().assertSuccess()
        val victim = (home / "victim").writeRaw("kept")
        writer.writeText("old", "before ").assertSuccess()
        (writer.root / "link").createSymlink(victim).assertSuccess()

        for (name in listOf("old", "new", "link")) {
            writer.openAppendOwnerOnly(name).assertSuccess().use { file ->
                file.append("line".encodeToByteArray()).assertSuccess()
            }
            (writer.root / name).assertPermissions(OWNER_READ_WRITE)
        }

        val written = listOf("old", "new", "link").map { (writer.root / it).readRaw() }
        assertEquals(listOf("before line", "line", "line"), written)
        assertEquals("kept", victim.readRaw())
        writer.close()
    }

    @Test
    fun `tryLockOwnerOnly makes or narrows a lock file to 600 by a path and below a shared writer`() {
        if (!locksHere) return println(NO_LOCKS)
        val writer = (home / "logs").writer().assertSuccess()
        val ways = listOf<(String) -> Result<FileLock, FileError>>(
            writer::tryLockOwnerOnly,
            { (writer.root / it).tryLockOwnerOnly() },
        )
        for ((val number = index, val lock = value) in ways.withIndex()) {
            val made = "made-$number"
            val wide = "wide-$number"
            (writer.root / wide).tryLock().assertSuccess().close()

            for (name in listOf(made, wide)) {
                lock(name).assertSuccess().use {
                    (writer.root / name).assertPermissions(OWNER_READ_WRITE)
                    assertEquals(true, (writer.root / name).tryLock().errorOrNull() is FileError.LockBusy)
                }
            }
        }
        writer.close()
    }
}
