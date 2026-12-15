package com.fromwau.kern.exec

import com.fromwau.kern.dirs.DirKind
import com.fromwau.kern.dirs.DirsError
import com.fromwau.kern.host.Errno
import com.fromwau.kern.host.NativeUnavailable
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path as KernPath
import com.fromwau.kern.path.toJavaPathOrNull
import com.fromwau.kern.path.toKernPath
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.test.support.linuxNumber
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.nio.file.attribute.PosixFilePermissions
import kotlin.io.path.createDirectories
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.readBytes
import kotlin.io.path.readText
import kotlin.io.path.writeBytes
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFails
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Timeout

/** Where kern's spawn helper is written for this user, and why one cannot be used. */
class SpawnHelperJvmTest {
    private val cache = Files.createTempDirectory("kern-helper-test")
    private val helper = "kern's spawn helper, as the jar holds it".encodeToByteArray()
    private val jarHelper = ExecError::class.java.classLoader.getResourceAsStream(SPAWN_HELPER_RESOURCE)!!
        .use { it.readBytes() }

    @AfterTest
    fun cleanUp() {
        cache.toFile().walkBottomUp().forEach {
            it.setWritable(true)
            it.delete()
        }
    }

    private val ownerOnly = PosixFilePermissions.fromString("rwx------")

    private fun SpawnHelperFd.closed(): SpawnHelperFd = also { it.close() }

    private fun Path.permissions(): String = PosixFilePermissions.toString(Files.getPosixFilePermissions(this))

    @Test
    fun `a start runs the helper from memory and leaves no file in the cache folder`() {
        assumeTrue(Libc.memfdCreate != null, "this C library has no memfd_create, as before glibc 2.27")
        val command = Command(listOf("/bin/true"))

        val started = withHelper(HelperOverrides(cacheFolder = cache.kern())) { SystemStarter.start(command) }

        started.assertSuccess().drain()
        assertEquals(emptyList(), cache.listDirectoryEntries())
    }

    @Test
    fun `the helper is made in a sealed memfd where the system allows one`() {
        assumeTrue(Libc.memfdCreate != null, "this C library has no memfd_create, as before glibc 2.27")
        val made = spawnHelperFor({ Ok(cache.kern()) }, jarHelper).assertSuccess()
        try {
            val open = Path.of("/proc/self/fd/${made.fd}")

            assertEquals(null, made.file)
            assertEquals(true, Files.readSymbolicLink(open).toString().startsWith("/memfd:"))
            assertContentEquals(jarHelper, open.readBytes())
            assertFails { open.writeBytes("other".encodeToByteArray()) }
            assertEquals(emptyList(), cache.listDirectoryEntries())
        } finally {
            made.close()
        }
    }

    @Test
    fun `a start where the system refuses an executable memfd runs the helper from the cache folder`() {
        val overrides = HelperOverrides(cacheFolder = cache.kern(), noMemfd = NoMemfd.Refused)

        val started = withHelper(overrides) { SystemStarter.start(Command(listOf("/bin/true"))) }

        started.assertSuccess().drain()
        val written = cache.resolve("kern/exec").listDirectoryEntries()
        assertEquals(1, written.size)
        assertContentEquals(jarHelper, written.single().readBytes())
    }

    @Test
    fun `a start where the C library has no memfd_create is Unsupported OldLibc and writes nothing`() {
        val overrides = HelperOverrides(cacheFolder = cache.kern(), noMemfd = NoMemfd.Missing)

        val started = withHelper(overrides) { SystemStarter.start(Command(listOf("/bin/true"))) }

        assertEquals(Err(ExecError.Unsupported.Platform(NativeUnavailable.OldLibc)), started)
        assertEquals(emptyList(), cache.listDirectoryEntries())
    }

    @Test
    fun `the fallback runs the descriptor it hashed even when the file is replaced after`() {
        val helpers = SpawnHelperCache { spawnHelperFor({ Ok(cache.kern()) }, jarHelper, memfd = false) }
        val made = helpers.get().assertSuccess()
        val file = made.file!!.nio()
        assertEquals(file, Files.readSymbolicLink(Path.of("/proc/self/fd/${made.fd}")))
        Files.delete(file)
        file.writeText("#!/bin/sh\nexit 1\n")
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("r-x------"))

        val started = withHelper(HelperOverrides(cache = helpers)) { SystemStarter.start(Command(listOf("/bin/true"))) }

        started.assertSuccess().drain()
        made.close()
    }

    @Test
    fun `the fallback refuses a cache folder others may write and writes nothing to it`() {
        Files.setPosixFilePermissions(cache, PosixFilePermissions.fromString("rwxrwxrwx"))

        val answer = spawnHelperFor({ Ok(cache.kern()) }, helper, memfd = false)

        assertEquals(Err(unusable(HelperProblem.FolderUntrusted, cache.kern())), answer)
        assertEquals(emptyList(), cache.listDirectoryEntries())
    }

    @Test
    fun `the fallback refuses a cache folder others may read and writes nothing to it`() {
        Files.setPosixFilePermissions(cache, PosixFilePermissions.fromString("rwxr-xr-x"))

        val answer = spawnHelperFor({ Ok(cache.kern()) }, helper, memfd = false)

        assertEquals(Err(unusable(HelperProblem.FolderUntrusted, cache.kern())), answer)
        assertEquals(emptyList(), cache.listDirectoryEntries())
    }

    @Test
    fun `the fallback refuses a kern folder below the cache folder that others may write`() {
        val kern = cache.resolve("kern").createDirectories()
        Files.setPosixFilePermissions(kern, PosixFilePermissions.fromString("rwxrwxr-x"))

        val answer = spawnHelperFor({ Ok(cache.kern()) }, helper, memfd = false)

        assertEquals(Err(unusable(HelperProblem.FolderUntrusted, kern.kern())), answer)
    }

    @Test
    fun `the helper is written once for this user with owner-only permissions and then reused`() {
        val first = spawnHelperIn(cache.kern(), helper).assertSuccess().closed().file!!.nio()
        val writtenAt = Files.getLastModifiedTime(first)
        Files.setLastModifiedTime(first, FileTime.fromMillis(writtenAt.toMillis() - 60_000))
        val again = spawnHelperIn(cache.kern(), helper).assertSuccess().closed().file!!.nio()

        assertEquals(first, again)
        assertEquals(writtenAt.toMillis() - 60_000, Files.getLastModifiedTime(again).toMillis())
        assertContentEquals(helper, first.readBytes())
        assertEquals("r-x------", first.permissions())
        assertEquals("rwx------", first.parent.permissions())
        assertEquals(listOf(first), first.parent.listDirectoryEntries())
    }

    @Test
    fun `a helper run without kern's socket refuses another protocol version on stderr before running anything`() {
        val written = spawnHelperIn(cache.kern(), jarHelper).assertSuccess().closed().file!!.nio()

        val run = ProcessBuilder(written.toString(), "99", "3").redirectErrorStream(true).start()
        val said = run.inputStream.bufferedReader().readText()

        assertEquals(SPAWN_HELPER_REFUSED, run.waitFor())
        assertEquals("kern spawn helper: speaks protocol $SPAWN_HELPER_PROTOCOL, asked for 99\n", said)
    }

    @Test
    fun `a start the helper refuses is HelperUnusable Refused and writes nothing to the child's stderr`() {
        val stderr = Files.createTempFile(cache, "stderr", ".txt")
        val command = Command(listOf("/bin/true"), stderr = Output.File(stderr.kern()))

        val started = withHelper(HelperOverrides(protocol = 99)) { SystemStarter.start(command) }

        assertEquals(Err(unusable(HelperProblem.Refused)), started)
        assertEquals("", stderr.readText())
    }

    @Test
    // A helper that reads the message cut short waits for the rest forever.
    @Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    fun `a message of the start longer than the helper reads is refused by the helper`() {
        val command = Command(listOf("/bin/true", "x".repeat(100_000)))

        val started = withHelper(HelperOverrides(messageBytes = 70_000)) { SystemStarter.start(command) }

        assertEquals(Err(unusable(HelperProblem.Refused)), started)
    }

    @Test
    // The helper waits for the rest of a start it never gets.
    @Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    fun `a start the socket will not take in one message fails naming why`() {
        val command = Command(listOf("/bin/true", "x".repeat(1_000_000)))

        val started = withHelper(HelperOverrides(messageBytes = Int.MAX_VALUE)) { SystemStarter.start(command) }

        assertEquals(Err(ExecError.StartFailed(command.argv, SystemCause.Other, EMSGSIZE)), started)
    }

    @Test
    // A helper left running after its overlong greeting would be waited for forever.
    @Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    fun `a message from the helper longer than kern reads is Unsupported`() {
        val fake = cache.resolve("fake-helper")
        fake.writeText("#!/bin/sh\nprintf '%0600d' 0 >&3\nexec sleep 600\n")
        Files.setPosixFilePermissions(fake, PosixFilePermissions.fromString("r-x------"))
        val overrides = HelperOverrides(path = fake.kern())

        val started = withHelper(overrides) { SystemStarter.start(Command(listOf("/bin/true"))) }

        assertEquals(Err(unusable(HelperProblem.Refused)), started)
    }

    @Test
    // A helper left running after its overlong failure report would be waited for forever.
    @Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    fun `a failure report from the helper longer than kern reads is Unsupported`() {
        val fake = cache.resolve("fake-helper")
        fake.writeText("#!/bin/sh\nprintf '\\000' >&3\nprintf '%0600d' 0 >&3\nexec sleep 600\n")
        Files.setPosixFilePermissions(fake, PosixFilePermissions.fromString("r-x------"))
        val overrides = HelperOverrides(path = fake.kern())

        val started = withHelper(overrides) { SystemStarter.start(Command(listOf("/bin/true"))) }

        assertEquals(Err(unusable(HelperProblem.Refused)), started)
    }

    @Test
    fun `writing the helper leaves the helper of another kern version beside it`() {
        val folder = cache.resolve("kern/exec").createDirectories(PosixFilePermissions.asFileAttribute(ownerOnly))
        val other = folder.resolve("spawn-helper-0123456789abcdef")
        other.writeBytes("another kern's helper".encodeToByteArray())
        Files.setPosixFilePermissions(other, PosixFilePermissions.fromString("r-x------"))

        val written = spawnHelperIn(cache.kern(), helper).assertSuccess().closed().file!!.nio()

        // A JVM on that kern version may still be running it by its path.
        assertEquals(setOf(written, other), folder.listDirectoryEntries().toSet())
    }

    @Test
    fun `a helper that could not be made is made again at the next start`() {
        val made = SpawnHelperFd(fd = -1, file = cache.kern())
        val full = unusable(HelperProblem.NotStored, cache.kern(), SystemCause.NoSpace, errno = null)
        val answers = ArrayDeque(listOf(Err(full), Ok(made)))
        val helpers = SpawnHelperCache { answers.removeFirst() }

        assertEquals(Err(full), helpers.get())
        assertEquals(Ok(made), helpers.get())
        assertEquals(Ok(made), helpers.get())
    }

    @Test
    fun `a helper ended by a signal before its greeting fails that start alone`() {
        val argv = listOf("true").map(::OsString)

        val killed = helperEnded(argv, HelperEnd(exited = false, value = 2))
        val refused = helperEnded(argv, HelperEnd(exited = true, value = SPAWN_HELPER_REFUSED))

        assertEquals(ExecError.StartFailed(argv, SystemCause.Interrupted, errno = null), killed)
        assertEquals(unusable(HelperProblem.Refused), refused)
    }

    @Test
    fun `a helper killed before its greeting fails that start naming the signal`() {
        val fake = cache.resolve("fake-helper")
        fake.writeText("#!/bin/sh\nkill -KILL $$\n")
        Files.setPosixFilePermissions(fake, PosixFilePermissions.fromString("r-x------"))
        val command = Command(listOf("/bin/true"))

        val started = withHelper(HelperOverrides(path = fake.kern())) { SystemStarter.start(command) }

        assertEquals(Err(ExecError.StartFailed(command.argv, SystemCause.Interrupted, errno = null)), started)
    }

    @Test
    fun `a helper the system will not start for now fails that start alone`() {
        val argv = listOf("true").map(::OsString)

        val limited = helperSpawnFailed(argv, KernPath("/h"), Errno.EAGAIN.linuxNumber)
        val denied = helperSpawnFailed(argv, KernPath("/h"), Errno.EACCES.linuxNumber)

        assertEquals(ExecError.StartFailed(argv, SystemCause.WouldBlock, Errno.EAGAIN.linuxNumber), limited)
        val notRunnable = unusable(
            HelperProblem.NotRunnable,
            KernPath("/h"),
            SystemCause.Denied,
            Errno.EACCES.linuxNumber,
        )
        assertEquals(notRunnable, denied)
    }

    @Test
    fun `an unknown cache folder is CacheFolderUnknown carrying the dirs error`() {
        val unknown = DirsError.UnableToResolve(DirKind.Home)

        assertEquals(Err(ExecError.Unsupported.CacheFolderUnknown(unknown)), cacheHomeOf(Err(unknown)))
    }

    @Test
    fun `a jar without the helper is Unsupported`() {
        val answer = spawnHelperIn(cache.kern(), null)

        assertEquals(Err(unusable(HelperProblem.MissingFromJar)), answer)
    }

    @Test
    fun `a cache folder that cannot be written is HelperUnusable NotStored naming it`() {
        Files.setPosixFilePermissions(cache, PosixFilePermissions.fromString("r-x------"))

        val answer = spawnHelperIn(cache.kern(), helper)

        val folder = cache.resolve("kern/exec")
        assertEquals(Err(unusable(HelperProblem.NotStored, folder.kern(), SystemCause.Denied, errno = null)), answer)
    }

    @Test
    fun `a file at the helper's name with other content is HelperUnusable ForeignContent and left as it is`() {
        val written = spawnHelperIn(cache.kern(), helper).assertSuccess().closed().file!!.nio()
        Files.setPosixFilePermissions(written, PosixFilePermissions.fromString("rw-------"))
        written.writeBytes("other".encodeToByteArray())

        val answer = spawnHelperIn(cache.kern(), helper)

        assertEquals(Err(unusable(HelperProblem.ForeignContent, written.kern())), answer)
        assertContentEquals("other".encodeToByteArray(), written.readBytes())
    }
}

// The Linux number of the errno a socket answers for a message larger than it takes in one.
private const val EMSGSIZE = 90

private fun Path.kern(): KernPath = toKernPath()

private fun KernPath.nio(): Path = checkNotNull(toJavaPathOrNull())

/** Runs [start] with [overrides] for the spawn helpers it starts. */
private fun <T> withHelper(overrides: HelperOverrides, start: () -> T): T {
    testHelper.set(overrides)
    try {
        return start()
    } finally {
        testHelper.set(null)
    }
}
