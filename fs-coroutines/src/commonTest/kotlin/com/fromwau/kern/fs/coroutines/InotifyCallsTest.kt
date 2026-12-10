package com.fromwau.kern.fs.coroutines

import com.fromwau.kern.host.Errno
import com.fromwau.kern.host.valueHere
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/** What both inotify bindings answer for a call's result and the errno it left. */
class InotifyCallsTest {
    private val why = { "why" }

    @Test
    fun `a watch added is Added and a refused one says why by its errno`() {
        assertEquals(AddedWatch.Added(3), addedWatch(3, 0, why))
        assertEquals(AddedWatch.Missing, addedWatch(-1, Errno.ENOENT.linux, why))
        assertEquals(AddedWatch.Missing, addedWatch(-1, Errno.ENOTDIR.linux, why))
        assertEquals(AddedWatch.LimitReached("why"), addedWatch(-1, Errno.ENOSPC.linux, why))
        assertEquals(AddedWatch.Refused("why"), addedWatch(-1, EACCES, why))
    }

    @Test
    fun `a watch on a path whose links go round is Missing as for a dangling link`() {
        // ELOOP's Linux number on every architecture kern builds for.
        assertEquals(AddedWatch.Missing, addedWatch(-1, 40, why))
    }

    @Test
    fun `a path is missing for nothing there a file on the way or links going round and for nothing else`() {
        assertEquals(
            listOf(Errno.ENOENT, Errno.ENOTDIR, Errno.ELOOP),
            Errno.entries.filter { leavesPathMissing(it) },
        )
        assertEquals(false, leavesPathMissing(null))
    }

    @Test
    fun `a failed call names its errno as this platform numbers it`() {
        val here = assertNotNull(Errno.ELOOP.valueHere())

        assertEquals("open /w errno $here (ELOOP)", callFailed("open /w", here))
        assertEquals("open /w errno -1", callFailed("open /w", -1))
    }

    @Test
    fun `a wait is Ready for events alone and Quiet when woken or interrupted`() {
        assertEquals(InotifyWait.Ready, inotifyWait(ready = 1, wakeRevents = 0, errno = 0))
        assertEquals(InotifyWait.Quiet, inotifyWait(ready = 1, wakeRevents = 1, errno = 0))
        assertEquals(InotifyWait.Quiet, inotifyWait(ready = 0, wakeRevents = 0, errno = 0))
        assertEquals(InotifyWait.Quiet, inotifyWait(ready = -1, wakeRevents = 0, errno = Errno.EINTR.linux))
        assertEquals(InotifyWait.Failed, inotifyWait(ready = -1, wakeRevents = 0, errno = EBADF))
    }

    @Test
    fun `a read with nothing yet or interrupted is empty and any other failure is none`() {
        assertEquals(emptyList(), failedRead(Errno.EAGAIN.linux))
        assertEquals(emptyList(), failedRead(Errno.EINTR.linux))
        assertEquals(null, failedRead(EBADF))
    }

    @Test
    fun `a read holds each event with its watch its bits and the name without its padding`() {
        val events = event(wd = 1, mask = 0x100, name = "app.toml", padTo = 16) +
            event(wd = 2, mask = 0x400) +
            event(wd = 0x01020304, mask = 0x40000002, name = "Grüße", padTo = 8)

        assertEquals(
            listOf(
                InotifyRecord(1, 0x100, "app.toml"),
                InotifyRecord(2, 0x400, null),
                InotifyRecord(0x01020304, 0x40000002, "Grüße"),
            ),
            inotifyRecords(events + ByteArray(5), events.size),
        )
    }

    @Test
    fun `a name that fills its length without a NUL is read whole`() {
        assertEquals(listOf(InotifyRecord(7, 0x2, "abcd")), inotifyRecords(event(7, 0x2, "abcd", padTo = 4), 20))
    }

    @Test
    fun `a name that is not UTF-8 is read with a replacement character for each bad byte`() {
        val record = event(3, 0x8, name = null) + byteArrayOf(0x61, 0xFF.toByte(), 0x62, 0, 0, 0, 0, 0)
        record[12] = 8

        assertEquals(listOf(InotifyRecord(3, 0x8, "a\uFFFDb")), inotifyRecords(record, record.size))
    }

    @Test
    fun `an empty read holds no events`() {
        assertEquals(emptyList(), inotifyRecords(ByteArray(INOTIFY_BUFFER_BYTES), 0))
    }

    /** One `struct inotify_event` as Linux lays it out, little-endian, its [name] padded with NULs to [padTo]. */
    private fun event(
        wd: Int,
        mask: Int,
        name: String? = null,
        padTo: Int = 0,
    ): ByteArray {
        val nameBytes = name?.encodeToByteArray()?.copyOf(padTo) ?: ByteArray(0)
        val header = listOf(wd, mask, 0, nameBytes.size).flatMap { value ->
            List(Int.SIZE_BYTES) { (value shr (it * Byte.SIZE_BITS)).toByte() }
        }
        return header.toByteArray() + nameBytes
    }

    private companion object {
        const val EACCES = 13
        const val EBADF = 9
    }
}
