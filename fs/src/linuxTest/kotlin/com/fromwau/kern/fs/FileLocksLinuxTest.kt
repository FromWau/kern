@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.fs

import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertError
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.result.getOrNull
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.readBytes
import platform.posix.ENOENT
import platform.posix.FD_CLOEXEC
import platform.posix.F_GETFD
import platform.posix.F_WRLCK
import platform.posix.O_RDWR
import platform.posix.PATH_MAX
import platform.posix.close
import platform.posix.fcntl
import platform.posix.flock
import platform.posix.getpid
import platform.posix.open
import platform.posix.readlink

class FileLocksLinuxTest {
    private val dir = newTempDir()
    private val lockFile = dir / ".app.lock"

    @AfterTest
    fun cleanUp() {
        dir.deleteTree()
    }

    @Test
    fun `a new lock file is rw-r--r-- under a umask that lets the group write`() {
        withUmask(UMASK_002) { lockFile.tryLock().assertSuccess().close() }

        assertEquals(0b110_100_100, lockFile.mode())
    }

    @Test
    fun `a holder in this process is named by this process's pid`() {
        lockFile.tryLock().assertSuccess().use {
            val busy = lockFile.tryLock().assertError<FileError.LockBusy>()

            assertEquals(getpid().toLong(), busy.holderPid)
        }
    }

    @Test
    fun `a second name for a held lock file is LockBusy and the first holder keeps its lock`() {
        val other = dir / ".other.lock"
        lockFile.tryLock().assertSuccess().use {
            val _ = other.rawHardLinkTo(lockFile)

            val busy = other.tryLock()
            busy.getOrNull()?.close()

            assertEquals(Err(FileError.LockBusy(other, getpid().toLong(), waited = Duration.ZERO)), busy)
            assertTrue(isLockedByThisProcess(lockFile))
        }
        assertFalse(isLockedByThisProcess(lockFile))
        other.tryLock().assertSuccess().close()
    }

    @Test
    fun `a held lock file opened by a second name before that shows is LockBusy and the holder keeps its lock`() {
        val other = dir / ".other.lock"
        val blind = object : PosixCalls by NativeCalls {
            override fun statusAt(
                folder: Int,
                name: OsString,
                followLast: Boolean,
            ): Answer<PosixStatus> = Answer.Failed(ENOENT)
        }
        fun tryOther() = Opening(blind, other, followLinks = false).tryLock(permissions = null, NEW_FILE_MODE)
        lockFile.tryLock().assertSuccess().use {
            val _ = other.rawHardLinkTo(lockFile)

            repeat(2) { assertEquals(OsLock.Busy(getpid().toLong()), tryOther()) }

            assertTrue(isLockedByThisProcess(lockFile))
        }
        assertEquals(emptyList(), heldOpenAtOrBelow(dir))
        assertIs<OsLock.Held>(tryOther()).release()
    }

    /** Whether the system lists a lock of this process on [file]: each line ends in its pid, the file and the range. */
    private fun isLockedByThisProcess(file: Path): Boolean {
        val inode = checkNotNull(fileKeyOrNull(file)).inode
        return Path("/proc/locks").readText().assertSuccess().lines().any { " ${getpid()} " in it && ":$inode " in it }
    }

    @Test
    fun `a holder whose lock belongs to its open file and to no process is not named`() {
        lockFile.tryLock().assertSuccess().close()
        val descriptor = open(lockFile.toString(), O_RDWR)
        try {
            val taken = memScoped {
                val request = alloc<flock>()
                request.l_type = F_WRLCK.convert()
                request.l_pid = 0
                fcntl(descriptor, F_OFD_SETLK, request.ptr)
            }
            assertEquals(0, taken)

            assertEquals(null, lockFile.tryLock().assertError<FileError.LockBusy>().holderPid)
        } finally {
            close(descriptor)
        }
    }

    @Test
    fun `a FIFO at the lock path is NotRegularFile`() {
        val fifo = (dir / "pipe.lock").makeFifo()

        assertEquals(Err(FileError.NotRegularFile(fifo, FileType.Fifo)), fifo.withLock { })
        assertEquals(Err(FileError.NotRegularFile(fifo, FileType.Fifo)), fifo.tryLock())
    }

    @Test
    fun `a lock's descriptor is closed on exec`() {
        lockFile.tryLock().assertSuccess().use {
            val flags = descriptorsOn(lockFile.canonicalPath().assertSuccess()).map { fcntl(it, F_GETFD) }

            assertEquals(listOf(FD_CLOEXEC), flags.map { it and FD_CLOEXEC })
        }
    }

    @Test
    fun `a release the OS refuses after the block returned goes to onReleaseFailed and the call answers the value`() {
        val reported = mutableListOf<Path>()
        val before = FileLocks.onReleaseFailed
        FileLocks.onReleaseFailed = { file, _ -> reported += file }
        val answer = try {
            lockFile.withLock {
                // Closed behind the lock's back, so its own close fails with EBADF.
                close(descriptorsOn(lockFile.canonicalPath().assertSuccess()).single())
                "ran"
            }
        } finally {
            FileLocks.onReleaseFailed = before
        }

        assertEquals(Ok("ran"), answer)
        assertEquals(listOf(lockFile), reported)
    }

    /** The descriptors this process has open on [file], as `/proc/self/fd` lists them. */
    private fun descriptorsOn(file: Path): List<Int> = (0 until 1024).filter { descriptor ->
        memScoped {
            val target = allocArray<ByteVar>(PATH_MAX)
            val length = readlink("/proc/self/fd/$descriptor", target, PATH_MAX.convert())
            length > 0 && target.readBytes(length.toInt()).decodeToString() == file.toString()
        }
    }
}

// Kotlin/Native's headers leave it out.
private const val F_OFD_SETLK = 37
