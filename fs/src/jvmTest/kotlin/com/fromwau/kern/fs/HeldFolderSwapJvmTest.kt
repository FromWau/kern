package com.fromwau.kern.fs

import com.fromwau.kern.fs.test.mkfifo
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.toKernPath
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.test.support.io
import java.io.RandomAccessFile
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlinx.io.files.SystemFileSystem
import org.junit.jupiter.api.Timeout

/** What a walk on the JVM makes of a folder swapped for something else between its listing and its hold. */
class HeldFolderSwapJvmTest {
    private val dir = newTempDir()
    private val lookups = RecordingLookups()

    @AfterTest
    fun cleanUp() {
        dir.deleteTree()
    }

    private fun openDescriptors(): Int = SystemFileSystem.list(Path("/proc/self/fd").io).map { it.toKernPath() }.size

    private fun walk(): List<Result<WalkEntry, WalkFailure>> =
        dir.walkTopDownWith(lookups, Symlinks.AsLinks).assertSuccess().toList()

    private fun Path.becomeFile() {
        deleteTree()
        writeRaw("x")
    }

    private fun Path.becomeFifo() {
        deleteTree()
        mkfifo().assertSuccess()
    }

    @Test
    fun `a folder swapped for a file before it is held is Changed and leaves no descriptor open`() {
        val sub = dir / "sub"
        createDirectoriesRaw(sub)
        (sub / "a").writeRaw("a")
        // A first walk loads what it needs, such as a class from a jar the JVM then keeps open, before the count.
        val _ = walk()
        sub.deleteTree()
        createDirectoriesRaw(sub)
        (sub / "a").writeRaw("a")
        val before = openDescriptors()
        lookups.before(Lookup.Hold, sub) { sub.becomeFile() }

        val walked = walk()

        assertEquals(listOf(Ok(WalkEntry.Skipped(sub, Path("sub"), WalkSkip.Changed))), walked)
        assertEquals(before, openDescriptors(), "open descriptors before the walk and after it")
    }

    @Test
    @Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    fun `a folder swapped for a FIFO before it is held does not hold up the walk`() {
        val sub = dir / "sub"
        createDirectoriesRaw(sub)
        (sub / "a").writeRaw("a")
        lookups.before(Lookup.Hold, sub) { sub.becomeFifo() }
        val walked = AtomicReference<List<Result<WalkEntry, WalkFailure>>>()

        val walker = thread(name = "walk-into-fifo") { walked.set(walk()) }
        walker.join(WAIT_MILLIS)
        val heldUp = walker.isAlive
        // Opened read-write, a FIFO never waits, and counts as the writer a waiting reader needs.
        if (heldUp) RandomAccessFile(sub.toString(), "rw").use { walker.join(WAIT_MILLIS) }

        assertFalse(heldUp, "the walk waited for a writer on the FIFO")
    }

    private companion object {
        const val WAIT_MILLIS = 5_000L
    }
}
