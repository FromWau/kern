package com.fromwau.kern.fs

import com.fromwau.kern.path.Path
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.text.InternalKernApi
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlinx.io.IOException

/** A lock whose OS release throws, as `FileChannel.close` can on the JVM. */
@OptIn(InternalKernApi::class)
class FileLockReleaseTest {
    private val dir = newTempDir()
    private val lockFile = dir / ".app.lock"

    @AfterTest
    fun cleanUp() {
        dir.deleteTree()
    }

    private fun lockThatWillNotRelease(): FileLock = lockFile
        .attemptLock(gate = lockFile.lockGate().assertSuccess(), unopened = ::lockFailed) { heldNeverReleased() }
        .assertSuccess()

    private fun heldNeverReleased() = OsLock.Held(key = null) { throw IOException("the OS kept the lock") }

    private class Boom : RuntimeException("the work failed")

    @Test
    fun `an attempt that throws leaves the lock free for the next one`() {
        if (!locksHere) return println(NO_LOCKS)
        val gate = lockFile.lockGate().assertSuccess()
        var releases = 0
        // A full heap throws an Error at any step, here as the lock is asked for and once it is held.
        val steps = listOf<() -> OsLock>(
            { throw NoRoom() },
            { OsLock.Held(FileKey(1, 1), deleted = { throw NoRoom() }) { releases++ } },
        )

        for (osLock in steps) {
            val _ = assertFailsWith<NoRoom> { lockFile.attemptLock(gate, ::lockFailed, osLock = osLock) }
            lockFile.tryLock().assertSuccess().close()
        }

        assertEquals(1, releases)
    }

    private class NoRoom : Error("no room on the heap")

    @Test
    fun `closing a lock the OS will not release does not throw`() {
        if (!locksHere) return println(NO_LOCKS)
        lockThatWillNotRelease().close()
    }

    @Test
    fun `a block that returns while the release fails answers its value and reports the failure`() {
        if (!locksHere) return println(NO_LOCKS)
        val reported = reportedReleaseFailures {
            assertEquals("ran", lockThatWillNotRelease().runThenRelease { "ran" })
        }

        assertEquals(listOf(ReleaseFailure(lockFile, "the OS kept the lock")), reported)
        lockFile.tryLock().assertSuccess().close()
    }

    @Test
    fun `a return out of the block while the release fails reports the failure`() {
        if (!locksHere) return println(NO_LOCKS)
        val lock = lockThatWillNotRelease()

        val reported = reportedReleaseFailures { assertEquals("early", returnedFrom(lock)) }

        assertEquals(listOf(ReleaseFailure(lockFile, "the OS kept the lock")), reported)
    }

    private fun returnedFrom(lock: FileLock): String {
        lock.runThenRelease { return "early" }
    }

    /**
     * Runs [work] with [FileLocks.onReleaseFailed] recording each failed release in place of printing it, and answers
     * the lock files and failure messages it was told of.
     */
    private fun reportedReleaseFailures(work: () -> Unit): List<ReleaseFailure> {
        val reported = mutableListOf<ReleaseFailure>()
        val before = FileLocks.onReleaseFailed
        FileLocks.onReleaseFailed = { file, failure -> reported += ReleaseFailure(file, failure.message) }
        try {
            work()
        } finally {
            FileLocks.onReleaseFailed = before
        }
        return reported
    }

    @Test
    fun `a throw from the block is rethrown as it is and its failed release is not reported`() {
        if (!locksHere) return println(NO_LOCKS)
        val boom = Boom()

        val reported = reportedReleaseFailures {
            val thrown = assertFailsWith<Boom> { lockThatWillNotRelease().runThenRelease { throw boom } }
            assertSame(boom, thrown)
        }

        assertEquals(emptyList(), reported)
    }

    @Test
    fun `a cancelled block stays cancelled when the release fails`() {
        if (!locksHere) return println(NO_LOCKS)
        val cancelled = CancellationException("cancelled")

        val thrown = assertFailsWith<CancellationException> {
            lockThatWillNotRelease().runThenRelease { throw cancelled }
        }

        assertSame(cancelled, thrown)
    }

    @Test
    fun `a throw from a build is rethrown as it is when the claim of its stage will not release`() {
        if (!locksHere) return println(NO_LOCKS)
        val boom = Boom()
        val site = dir / "site"

        val thrown = assertFailsWith<Boom> {
            site.buildInStage(site.makeStage { heldNeverReleased() }) { throw boom }
        }

        assertSame(boom, thrown)
        assertEquals(emptyList(), fileCalls.list(dir))
    }
}

private data class ReleaseFailure(val file: Path, val message: String?)
