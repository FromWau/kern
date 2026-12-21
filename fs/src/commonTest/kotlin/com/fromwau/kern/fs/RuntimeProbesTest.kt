package com.fromwau.kern.fs

import com.fromwau.kern.result.Ok
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

// The probes and host decisions choose which tests run; one wrongly false would turn every test it guards into a pass.
class RuntimeProbesTest {
    // The probes work in the run folder, which exists while a test's own folder does.
    private val dir = newTempDir()

    @AfterTest
    fun cleanUp() {
        dir.deleteTree()
    }

    @Test
    fun `every probe answers true off WASI and as its runtime does on WASI`() {
        val offWasi = wasiRuntime == null
        assertEquals(offWasi, chmodHere, "chmodHere")
        assertEquals(offWasi, anyLinkTargetHere, "anyLinkTargetHere")
        assertEquals(offWasi, workingDirectoryHere, "workingDirectoryHere")
    }

    @Test
    fun `a lock is taken wherever the lock tests run`() {
        assertEquals(locksHere, lockUnsupportedHere(dir) == null)
    }

    @Test
    fun `a file time finer than the second is kept wherever the exact time tests run`() {
        val file = (dir / "a.txt").writeRaw("")
        val time = Instant.fromEpochSeconds(1_000_000_000, 500_000_000)
        setLastModified(file, time)

        assertEquals(exactTimesHere, file.modifiedAt() == Ok(time))
    }
}
