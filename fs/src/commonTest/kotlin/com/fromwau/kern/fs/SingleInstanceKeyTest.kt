package com.fromwau.kern.fs

import com.fromwau.kern.dirs.AppDirs
import com.fromwau.kern.dirs.BaseDirs
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.assertSuccess
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration

class SingleInstanceKeyTest {
    private val dir = newTempDir()
    private val app: AppDirs = BaseDirs.under(dir / "home").forApp("app").assertSuccess()
    private val links = TestLinks()
    private val out = dir / "out"

    @AfterTest
    fun cleanUp() {
        links.removeAll()
        dir.deleteTree()
    }

    /** A second instance for [key] while [first] holds one: LockBusy naming this process. */
    private fun assertBusy(
        first: InstanceLock,
        key: Path,
    ) {
        assertEquals(
            Err(FileError.LockBusy(first.lockFile, currentProcessIdOrNull(), Duration.ZERO)),
            app.singleInstance(key),
        )
    }

    @Test
    fun `a key spelled with dot dot and a trailing slash is the same instance as the folder`() {
        if (!locksHere) return println(NO_LOCKS)
        createDirectoriesRaw(out)
        createDirectoriesRaw(dir / "src")

        app.singleInstance(out).assertSuccess().use { assertBusy(it, Path("$dir/src/../out/")) }
    }

    @Test
    fun `a key that is a link to the folder is the same instance as the folder`() {
        if (!locksHere) return println(NO_LOCKS)
        createDirectoriesRaw(out)
        val link = links.make(dir / "link", out)

        app.singleInstance(out).assertSuccess().use { assertBusy(it, link) }
    }

    @Test
    fun `a key not made yet takes an instance and leaves its lock and pid file in state`() {
        if (!locksHere) return println(NO_LOCKS)
        val held = app.singleInstance(dir / "later" / "out").assertSuccess()

        held.use {
            assertEquals(app.state, it.lockFile.parentOrNull())
            assertEquals(app.state, it.pidFile.parentOrNull())
            assertEquals("${currentProcessIdOrNull()}\n", it.pidFile.readRaw())
            assertTrue(it.lockFile.nameOrEmpty().startsWithText(".out-"))
        }
    }

    @Test
    fun `two keys with one last name are two instances`() {
        if (!locksHere) return println(NO_LOCKS)
        createDirectoriesRaw(dir / "a" / "out")
        createDirectoriesRaw(dir / "b" / "out")

        app.singleInstance(dir / "a" / "out").assertSuccess().use {
            app.singleInstance(dir / "b" / "out").assertSuccess().close()
        }
    }

    @Test
    fun `an instance name is the last name and the FNV-1a hash of the resolved path`() {
        assertEquals("out-4c2894b7bcda536c", instanceNameOf(Path("/srv/site/out")))
    }

    @Test
    fun `an instance name of a socket path is its last name and the hash of its bytes`() {
        assertEquals("app.sock-9a76fb8d6d902c83", instanceNameOf(Path("/srv/app.sock")))
    }

    @Test
    fun `two keys apart by one byte not in UTF-8 take two instances`() {
        val names = listOf(0xE9, 0xE8).map { last ->
            OsString.fromEncodedBytesOrNull(byteArrayOf(0x63, 0x61, 0x66, last.toByte()))
                ?: return println("names not in UTF-8 are not names on this host")
        }

        assertNotEquals(instanceNameOf(Path("/srv") / names[0]), instanceNameOf(Path("/srv") / names[1]))
    }

    @Test
    fun `an instance name of a last name too long for a lock file is cut to fit`() {
        val name = instanceNameOf(Path("/srv/" + "é".repeat(127)))

        assertNull(name.nameProblem())
        assertEquals(LONGEST_NAME_BYTES, ".$name.lock".encodeToByteArray().size)
        assertTrue(name.startsWith("é".repeat(116) + "-"))
    }

    @Test
    fun `an instance name never cuts a character in two`() {
        val name = instanceNameOf(Path("/srv/a" + "é".repeat(127)))

        assertTrue(name.startsWith("a" + "é".repeat(115) + "-"))
    }

    @Test
    fun `a key whose last name is long takes an instance`() {
        if (!locksHere) return println(NO_LOCKS)
        app.singleInstance(dir / "a".repeat(250)).assertSuccess().use {
            assertTrue(it.lockFile.nameOrEmpty().byteSize() <= LONGEST_NAME_BYTES)
        }
    }
}
