package com.fromwau.kern.fs

import com.fromwau.kern.path.OsString
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

/** macOS's structs read from bytes laid out as xnu's `sys/stat.h` and `sys/dirent.h` give them, on any system. */
class MacLayoutJvmTest {
    private fun laidOut(
        bytes: Int,
        fill: ByteBuffer.() -> Unit,
    ): MemorySegment {
        val written = ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder()).apply(fill)
        // Aligned as the C struct is, which a buffer's memory need not be.
        return Arena.ofAuto()
            .allocate(bytes.toLong(), Long.SIZE_BYTES.toLong())
            .copyFrom(MemorySegment.ofBuffer(written.rewind()))
    }

    @Test
    fun `a status is read from macOS struct stat`() {
        val status = laidOut(144) {
            putInt(0, 16_777_234)
            putShort(4, 0x81a4.toShort())
            putShort(6, 3)
            putLong(8, 99_887_766_554)
            putInt(16, -2)
            putInt(20, 20)
            putLong(48, 1_700_000_000).putLong(56, 123_456_789)
            putLong(64, 1_700_000_001).putLong(72, 5)
            putLong(96, 5_000_000_000)
        }.macStatus()

        assertEquals(FileKey(16_777_234, 99_887_766_554), status.key)
        assertEquals(FileType.Regular, status.type)
        assertEquals(0x81a4, status.mode)
        assertEquals(3, status.links)
        // nobody, whose uid is -2 as an unsigned number.
        assertEquals(4_294_967_294, status.user)
        assertEquals(20, status.group)
        assertEquals(Instant.fromEpochSeconds(1_700_000_000, 123_456_789), status.modifiedAt)
        assertEquals(Instant.fromEpochSeconds(1_700_000_001, 5), status.changedAt)
        assertEquals(5_000_000_000, status.size)
    }

    @Test
    fun `a name is read from macOS struct dirent by its length`() {
        val name = "naïve".encodeToByteArray()
        val entry = laidOut(1048) {
            putShort(18, name.size.toShort())
            put(21, name)
            put(21 + name.size, 'x'.code.toByte())
        }

        assertEquals(OsString("naïve"), entry.macEntryName())
    }

    @Test
    fun `a lock on the whole file is asked for and answered in macOS struct flock`() {
        val writeLock: Short = 3
        val asked = laidOut(24) { putShort(20, writeLock) }
        val held = laidOut(24) { putInt(16, 4321).putShort(20, writeLock) }
        val free = laidOut(24) { putShort(20, 2) }

        Arena.ofConfined().use { arena -> assertEquals(-1, macLockLayout.wholeFile(arena).mismatch(asked)) }
        assertEquals(4321, macLockLayout.pidOf(held))
        assertEquals(listOf(false, true), listOf(held, free).map(macLockLayout::isUnlocked))
    }
}
