package com.fromwau.kern.fs.coroutines

import com.fromwau.kern.ffm.CapturedErrno
import com.fromwau.kern.ffm.libcHandle
import com.fromwau.kern.fs.FileLocks
import com.fromwau.kern.fs.deleteRecursively
import com.fromwau.kern.fs.div
import com.fromwau.kern.fs.realPath
import com.fromwau.kern.fs.test.scratchDir
import com.fromwau.kern.result.assertSuccess
import java.io.RandomAccessFile
import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.ValueLayout.JAVA_INT
import java.nio.file.Files
import kotlin.io.path.Path as JavaPath
import kotlin.io.path.listDirectoryEntries
import kotlinx.coroutines.test.runTest
import kotlinx.io.files.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Closes the lock's descriptor through the C library's `close`, which the JDK has no call for, by its foreign function
 * API. Linux only, for `/proc/self/fd`.
 */
class AwaitLockReleaseJvmTest : AwaitLockReleaseTest() {
    private val closed = mutableListOf<Int>()

    private companion object {
        // Open before any number is freed, so it never takes one of them; held for the whole run, never collected.
        val devNull = RandomAccessFile("/dev/null", "r")

        const val F_GETFD = 1
        const val EBADF = 9

        val close = libcHandle("close", FunctionDescriptor.of(JAVA_INT, JAVA_INT))
        val dup2 = libcHandle("dup2", FunctionDescriptor.of(JAVA_INT, JAVA_INT, JAVA_INT))
        val fcntl = libcHandle("fcntl", FunctionDescriptor.of(JAVA_INT, JAVA_INT, JAVA_INT), CapturedErrno.OPTION)
    }

    override fun closeDescriptorOn(file: Path) {
        val fd = descriptorsOn(file.toString()).single()
        assertEquals(0, close.invokeWithArguments(fd))
        closed += fd
    }

    // The JDK's close failed on each of these, which leaves a cleaner that closes the number on a later collection,
    // whoever holds it by then; /dev/null put there takes the close instead of a later test's descriptor.
    // A number the JVM reused meanwhile is someone's open descriptor again, which a dup2 would silently replace.
    @AfterTest
    fun giveBackTheNumbers() {
        check(devNull.fd.valid())
        val source = descriptorsOn("/dev/null").first()
        check(!isFree(source))
        val (free, reused) = closed.partition(::isFree)
        free.forEach { fd -> assertEquals(fd, dup2.invokeWithArguments(source, fd)) }
        closed.clear()
        assertEquals(emptyList(), reused, "descriptors reused before they were given back, left alone")
    }

    @Test
    fun `a file opened after a failed release stays open through a garbage collection`() = runTest {
        val dir = scratchDir()
        val lockFile = dir / ".app.lock"
        val before = FileLocks.onReleaseFailed
        FileLocks.onReleaseFailed = { _, _ -> }
        try {
            lockFile.awaitLock { closeDescriptorOn(lockFile.realPath().assertSuccess()) }.assertSuccess()
        } finally {
            FileLocks.onReleaseFailed = before
        }
        giveBackTheNumbers()

        RandomAccessFile((dir / "other").toString(), "rw").use { other ->
            repeat(5) {
                System.gc()
                Thread.sleep(100)
            }
            other.write(1)
        }
        val _ = dir.deleteRecursively()
    }

    /** The numbers of this process's descriptors open on [target]. */
    private fun descriptorsOn(target: String): List<Int> = JavaPath("/proc/self/fd").listDirectoryEntries()
        .filter { runCatching { Files.readSymbolicLink(it).toString() }.getOrNull() == target }
        .map { it.fileName.toString().toInt() }

    /** Whether [fd] names no open descriptor: `fcntl(fd, F_GETFD)` answers -1 with `EBADF`. */
    private fun isFree(fd: Int): Boolean = Arena.ofConfined().use { arena ->
        val state = CapturedErrno.allocate(arena)
        val answer = fcntl.invokeWithArguments(state, fd, F_GETFD) as Int
        answer == -1 && CapturedErrno.of(state) == EBADF
    }
}
