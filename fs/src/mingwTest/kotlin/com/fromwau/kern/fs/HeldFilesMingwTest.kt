package com.fromwau.kern.fs

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.io.buffered
import kotlinx.io.readString
import kotlinx.io.writeString

/** A held file reads and syncs through its open handle, as other platforms do through their descriptor. */
class HeldFilesMingwTest {
    private val dir = newTempDir()

    @AfterTest
    fun cleanUp() = dir.deleteTree()

    @Test
    fun `a held file syncs and reads back what was written once its name is gone`() {
        val path = dir / "held.toml"

        val read = createHeldFile(path).use { held ->
            held
                .sink()
                .buffered()
                .use { it.writeString("a = 1") }
            fileCalls.delete(path, mustExist = true)
            held.sync()
            held
                .source()
                .buffered()
                .use { it.readString() }
        }

        assertEquals("a = 1", read)
    }
}
