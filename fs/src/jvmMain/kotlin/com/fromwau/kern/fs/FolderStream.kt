package com.fromwau.kern.fs

import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.fromSystemBytes
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.JAVA_BYTE
import java.lang.foreign.ValueLayout.JAVA_SHORT

/** The fields of Linux's `struct linux_dirent64` a listing reads, by their byte offsets. */
private enum class DirentField(val offset: Long) {
    RECORD_LENGTH(16L),
    NAME(19L),
}

// Room for 32 names of the longest length, 255 bytes, with their headers.
private const val READ_BYTES = 8192L
private const val RECORD_ALIGNMENT = 8L

/**
 * The folder open as [fd], read a buffer at a time by [fill], which answers as Linux's `getdents64` does: the bytes
 * it wrote, 0 at the end, or -1 for a failure whose errno [errno] answers. [arena] holds the buffer until [close].
 */
internal class FolderStream(
    val fd: Int,
    private val arena: Arena,
    private val fill: (buffer: MemorySegment) -> Long,
    private val errno: () -> Int,
) : AutoCloseable {
    private val buffer = arena.allocate(READ_BYTES, RECORD_ALIGNMENT)
    private var at = 0L
    private var filled = 0L

    /** The next entry, read from the buffer, refilled when every entry in it was read. */
    fun read(): FolderRead {
        if (at == filled) {
            var wrote = fill(buffer)
            while (wrote < 0L && errno() == -interrupted) wrote = fill(buffer)
            if (wrote < 0L) return FolderRead.Failed(errno())
            if (wrote == 0L) return FolderRead.End
            at = 0L
            filled = wrote
        }
        val name = nameAt(at + DirentField.NAME.offset)
        at += buffer.get(JAVA_SHORT, at + DirentField.RECORD_LENGTH.offset).toUShort().toLong()
        return FolderRead.Entry(OsString.fromSystemBytes(name))
    }

    /** The NUL-terminated name starting at [start] in the buffer, as its bytes. */
    private fun nameAt(start: Long): ByteArray {
        var end = start
        while (buffer.get(JAVA_BYTE, end) != 0.toByte()) end++
        return buffer.asSlice(start, end - start).toArray(JAVA_BYTE)
    }

    /** Frees the buffer; [fd] stays open. */
    override fun close() = arena.close()
}
