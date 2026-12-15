package com.fromwau.kern.fs

import com.fromwau.kern.fs.test.mkfifo
import com.fromwau.kern.host.effectiveUserId
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.assertSuccess
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path as NioPath
import java.nio.file.Paths
import java.nio.file.attribute.FileTime
import java.nio.file.attribute.PosixFilePermissions
import java.nio.file.attribute.UserPrincipal
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import com.fromwau.kern.path.Path
import org.junit.jupiter.api.Assumptions.assumeTrue

class FileInfoJvmTest {
    private val dir = newTempDir()

    @AfterTest
    fun cleanUp() {
        dir.deleteTree()
    }

    @Test
    fun `a chmod moves changedAt and leaves modifiedAt`() {
        assumeTrue(hasUnixView, "this file system has no unix attributes")
        val file = (dir / "a.txt").writeRaw("a")
        val nio = Paths.get(file.toString())
        Files.setLastModifiedTime(nio, FileTime.from(java.time.Instant.parse("2001-02-03T04:05:06Z")))
        val before = file.info().assertSuccess()
        // The kernel stamps a change from a clock that can trail this one by a tick.
        val chmodAt = Clock.System.now() - 1.seconds

        Files.setPosixFilePermissions(nio, PosixFilePermissions.fromString("rw-------"))
        val after = file.info().assertSuccess()

        val old = Instant.parse("2001-02-03T04:05:06Z")
        assertEquals(old, before.modifiedAt)
        assertEquals(old, after.modifiedAt)
        val changed = assertNotNull(after.changedAt)
        assertTrue(changed >= assertNotNull(before.changedAt), "changedAt went back: $before, then $after")
        assertTrue(changed >= chmodAt, "changedAt $changed is from before the chmod at $chmodAt")
        assertEquals(Permissions(0b110_000_000), after.permissions)
    }

    @Test
    fun `a file this process made is owned by it`() {
        assumeTrue(hasUnixView, "this file system has no unix attributes")
        val file = (dir / "a.txt").writeRaw("a")

        assertEquals(true, file.info().assertSuccess().ownedByMe)
    }

    @Test
    fun `a file root owns gives every field, not owned by me`() {
        val passwd = Path("/etc/passwd")
        assumeTrue(hasUnixView && passwd.exists(), "no /etc/passwd with unix attributes here")
        assumeTrue(ownedByRootNotMe(passwd), "this test runs as root, or /etc/passwd is not root's")

        val info = passwd.info().assertSuccess()

        assertEquals(false, info.ownedByMe)
        assertEquals(unixView(passwd), info)
    }

    @Test
    fun `info of a FIFO names it as fileType does`() {
        assumeTrue(hasUnixView, "this file system has no unix attributes")
        val fifo = dir / "fifo"
        assumeTrue(fifo.mkfifo() is Result.Success, "no mkfifo")

        assertEquals(FileType.Fifo, fifo.info().assertSuccess().type)
        assertEquals(fifo.fileType().assertSuccess(), fifo.info().assertSuccess().type)
    }

    @Test
    fun `info of a file gives every field as the unix view holds it`() {
        assumeTrue(hasUnixView, "this file system has no unix attributes")
        val file = (dir / "a.txt").writeRaw("abc")
        val nio = Paths.get(file.toString())
        Files.setAttribute(nio, "unix:mode", 0b110_100_000)
        Files.setLastModifiedTime(nio, FileTime.from(java.time.Instant.parse("2001-02-03T04:05:06Z")))
        Files.createLink(Paths.get((dir / "b.txt").toString()), nio)

        val info = file.info().assertSuccess()

        assertEquals(FileType.Regular, info.type)
        assertEquals(3L, info.size)
        assertEquals(Instant.parse("2001-02-03T04:05:06Z"), info.modifiedAt)
        assertRecent(info.changedAt)
        assertEquals(Permissions(0b110_100_000), info.permissions)
        assertEquals(true, info.ownedByMe)
        assertEquals(2, info.links)
        assertEquals(unixView(file), info)
    }

    @Test
    fun `info of a folder gives every field as the unix view holds it`() {
        assumeTrue(hasUnixView, "this file system has no unix attributes")
        val folder = dir / "folder"
        createDirectoriesRaw(folder)
        val nio = Paths.get(folder.toString())
        Files.setAttribute(nio, "unix:mode", 0b001_111_101_000)
        Files.setLastModifiedTime(nio, FileTime.from(java.time.Instant.parse("2001-02-03T04:05:06Z")))

        val info = folder.info().assertSuccess()

        assertEquals(FileType.Directory, info.type)
        assertEquals(Instant.parse("2001-02-03T04:05:06Z"), info.modifiedAt)
        assertRecent(info.changedAt)
        assertEquals(Permissions(0b001_111_101_000), info.permissions)
        assertEquals(true, info.ownedByMe)
        assertEquals(unixView(folder), info)
    }

    @Test
    fun `info through a symlink gives the target's fields, and the link's own lookup the link's`() {
        assumeTrue(hasUnixView, "this file system has no unix attributes")
        val file = (dir / "a.txt").writeRaw("abc")
        val link = dir / "link"
        Files.createSymbolicLink(Paths.get(link.toString()), Paths.get(file.toString()))

        assertEquals(unixView(file), link.info().assertSuccess())
        assertEquals(unixView(link, LinkOption.NOFOLLOW_LINKS), ownFileInfoAt(link))
        assertEquals(FileType.Symlink, ownFileInfoAt(link).type)
    }

    @Test
    fun `info of a FIFO gives every field as the unix view holds it`() {
        assumeTrue(hasUnixView, "this file system has no unix attributes")
        val fifo = dir / "fifo"
        assumeTrue(fifo.mkfifo() is Result.Success, "no mkfifo")
        Files.setAttribute(Paths.get(fifo.toString()), "unix:mode", 0b110_000_000)

        val info = fifo.info().assertSuccess()

        assertEquals(FileType.Fifo, info.type)
        assertEquals(0L, info.size)
        assertRecent(info.changedAt)
        assertEquals(Permissions(0b110_000_000), info.permissions)
        assertEquals(true, info.ownedByMe)
        assertEquals(1, info.links)
        assertEquals(unixView(fifo), info)
    }

    private fun ownUser(): UserPrincipal =
        FileSystems.getDefault().userPrincipalLookupService.lookupPrincipalByName(System.getProperty("user.name"))

    /** Every field of [FileInfo] for [path], read straight from java.nio's whole unix view. */
    private fun unixView(
        path: Path,
        vararg options: LinkOption,
    ): FileInfo {
        assumeTrue(effectiveUserId != null, "this runtime cannot name its uid")
        val unix = Files.readAttributes(Paths.get(path.toString()), "unix:*", *options)
        val mode = unix.getValue("mode") as Int
        return FileInfo(
            type = fileTypeOfMode(mode),
            size = unix.getValue("size") as Long,
            modifiedAt = (unix.getValue("lastModifiedTime") as FileTime).toKotlinInstant(),
            changedAt = (unix.getValue("ctime") as FileTime).toKotlinInstant(),
            permissions = Permissions(mode and 0b111_111_111_111),
            ownedByMe = (unix.getValue("uid") as Int).toUInt().toLong() == effectiveUserId,
            links = unix.getValue("nlink") as Int,
        )
    }

    private fun ownedByRootNotMe(path: Path): Boolean =
        Files.getAttribute(Paths.get(path.toString()), "unix:uid") == 0 && ownUid != 0

    private val ownUid by lazy { Files.getAttribute(Paths.get((dir / "own").writeRaw("").toString()), "unix:uid") }

    // The kernel stamps a change from a clock that can trail this one by a tick.
    private val startedAt = Clock.System.now() - 1.seconds

    private fun assertRecent(changedAt: Instant?) {
        val at = assertNotNull(changedAt)
        assertTrue(at >= startedAt && at <= Clock.System.now(), "changedAt $at is not from this test")
    }

    private fun FileTime.toKotlinInstant(): Instant =
        toInstant().let { Instant.fromEpochSeconds(it.epochSecond, it.nano) }
}
