@file:OptIn(UnsafeWasmMemoryApi::class)

package com.fromwau.kern.fs

import com.fromwau.kern.host.Errno
import kotlin.time.Instant
import kotlin.wasm.unsafe.UnsafeWasmMemoryApi
import kotlin.wasm.unsafe.withScopedMemoryAllocator
import kotlinx.io.Buffer
import kotlinx.io.files.Path
import kotlinx.io.readByteArray

internal actual fun openFileSource(
    path: Path,
    followLinks: Boolean,
    streams: Boolean,
): FileSource {
    val fd = openReadable(streams, WasiOpening(path, followLinks))
    return ChunkedSource(
        READ_CHUNK_BYTES,
        readOnce = { chunk, size -> readSome(fd, path, chunk, size) },
        readInfo = { statOf(fd, path).toFileInfo() },
        onClose = { closeFd(fd, path) },
    )
}

internal actual fun openFileSink(
    path: Path,
    append: Boolean,
    permissions: Int?,
    followLinks: Boolean,
    newMode: Int,
): FileSink {
    refuseLinkUnless(followLinks, path)
    val oflags = if (append) OpenFlag.CREAT.bit else OpenFlag.CREAT.bit or OpenFlag.TRUNC.bit
    val fdflags = if (append) FdFlag.APPEND.bit else 0
    val fd = openAt(path, oflags, Right.WRITE_FILE, fdflags, follow = followLinks)
    val type = try {
        statOf(fd, path).fileType()
    } catch (e: OsCallFailure) {
        closeQuietly(fd)
        throw e
    }
    if (type != FileType.Regular) {
        closeQuietly(fd)
        throw NotRegularFileFailure(type)
    }
    return DescriptorSink(path, fd)
}

// Preview1 has no access call, so the write is tried, as is done on a FUSE file system.
internal actual fun checkWritable(path: Path) {
    val fd = openAt(path, oflags = 0, Right.WRITE_FILE, fdflags = 0, follow = true)
    closeFd(fd, path)
}

// Node's path_open follows a link whatever the lookup flags say, so a link is refused by looking first.
private fun refuseLinkUnless(
    followLinks: Boolean,
    path: Path,
) {
    if (followLinks) return
    if (ownFileTypeAt(path) == FileType.Symlink) throw wasiFailure(path, Errno.ELOOP.wasi)
}

internal fun closeQuietly(fd: Int) {
    fdClose(fd)
}

/** One open of [path] for reading, over preview1's file descriptors. */
private class WasiOpening(
    private val path: Path,
    private val followLinks: Boolean,
) : DescriptorCalls<Int> {
    private var lastFailure: OsCallFailure? = null

    override fun open(nonBlocking: Boolean): Opened<Int> = try {
        refuseLinkUnless(followLinks, path)
        Opened.Fd(openAt(path, oflags = 0, Right.READ_FILE, fdflags = 0, follow = followLinks))
    } catch (e: OsCallFailure) {
        lastFailure = e
        Opened.Failed(e.errno ?: UNKNOWN_ERRNO)
    }

    override fun typeThere(): FileType? = typeOrNull(path, followLinks)

    override fun typeOf(fd: Int): FileType = statOf(fd, path).fileType()

    override fun unblock(fd: Int): Exception? = null

    override fun close(fd: Int) = closeQuietly(fd)

    override fun failure(errno: Int): Exception = checkNotNull(lastFailure) { "no failed open" }
}

private const val UNKNOWN_ERRNO = -1

// One iovec per chunk: the buffer is in memory the scope owns, so it is copied out before the scope ends.
internal fun readSome(
    fd: Int,
    path: Path,
    chunk: ByteArray,
    size: Int,
): Int = withScopedMemoryAllocator { allocator ->
    val iovec = allocator.allocate(IOVEC_SIZE)
    val buffer = allocator.allocate(size)
    val read = allocator.allocate(Int.SIZE_BYTES)
    iovec.storeInt(buffer.address.toInt())
    (iovec + 4).storeInt(size)
    wasiCall(path) { fdRead(fd, iovec.address.toInt(), 1, read.address.toInt()) }
    val count = read.loadInt()
    for (index in 0 until count) chunk[index] = (buffer + index).loadByte()
    count
}

internal fun writeSome(
    fd: Int,
    path: Path,
    bytes: ByteArray,
    offset: Int,
    left: Int,
): Int = withScopedMemoryAllocator { allocator ->
    val size = minOf(left, WRITE_CHUNK_BYTES)
    val iovec = allocator.allocate(IOVEC_SIZE)
    val buffer = allocator.allocate(size)
    val written = allocator.allocate(Int.SIZE_BYTES)
    for (index in 0 until size) (buffer + index).storeByte(bytes[offset + index])
    iovec.storeInt(buffer.address.toInt())
    (iovec + 4).storeInt(size)
    wasiCall(path) { fdWrite(fd, iovec.address.toInt(), 1, written.address.toInt()) }
    written.loadInt()
}

private const val WRITE_CHUNK_BYTES = 65536

/** A sink writing straight to [fd], open on [path]; [beforeWrite] runs before each write, [onClose] on the first close. */
internal class DescriptorSink(
    private val path: Path,
    private val fd: Int,
    private val beforeWrite: () -> Unit = {},
    private val onClose: () -> Unit = { closeFd(fd, path) },
) : FileSink {
    private var closed = false

    override fun write(
        source: Buffer,
        byteCount: Long,
    ) {
        require(byteCount >= 0L) { "byteCount: $byteCount" }
        check(!closed) { "closed" }
        val bytes = source.readByteArray(byteCount.toInt())
        beforeWrite()
        var failure: OsCallFailure? = null
        writeEvery(
            bytes.size,
            path,
            writeOnce = { offset, left ->
                try {
                    writeSome(fd, path, bytes, offset, left).toLong()
                } catch (e: OsCallFailure) {
                    failure = e
                    -1L
                }
            },
            failed = { failure },
        )?.let { throw it.failure }
    }

    override fun setModifiedTime(time: Instant) {
        val nanos = time.preview1Nanos(path)
        wasiCall(path) { fdFilestatSetTimes(fd, 0L, nanos, FstFlag.MTIM.bit) }
    }

    // Preview1 files have no modes.
    override fun permissionBits(): Int? = null

    override fun setPermissions(bits: Int) = Unit

    override fun info(): FileInfo = statOf(fd, path).toFileInfo()

    override fun flush() = Unit

    override fun close() {
        if (closed) return
        closed = true
        onClose()
    }
}
