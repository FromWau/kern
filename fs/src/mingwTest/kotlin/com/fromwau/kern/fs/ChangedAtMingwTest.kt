package com.fromwau.kern.fs

import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.text.InternalKernApi
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.time.Instant

@OptIn(InternalKernApi::class)
class ChangedAtMingwTest {
    private val dir = newTempDir()

    @AfterTest
    fun cleanUp() {
        dir.deleteTree()
    }

    @Test
    fun `an attribute change moves changedAt and leaves modifiedAt`() {
        val file = (dir / "a.txt").writeRaw("a")
        val old = Instant.fromEpochSeconds(1_000_000_000)
        setLastModified(file, old)
        val before = file.info().assertSuccess()
        // Windows stamps file times from a clock that may tick only every 15.6 ms.
        val _ = sleepMillis(50)

        setFilePermissions(file, 0b100_100_100)
        val after = file.info().assertSuccess()

        assertEquals(old, after.modifiedAt)
        assertNotEquals(assertNotNull(before.changedAt), assertNotNull(after.changedAt))
    }
}
