@file:OptIn(UnsafeWasmMemoryApi::class)

package com.fromwau.kern.fs

import kotlin.time.Instant
import kotlin.wasm.unsafe.UnsafeWasmMemoryApi
import kotlin.wasm.unsafe.withScopedMemoryAllocator
import kotlinx.io.RawSink
import kotlinx.io.RawSource
import kotlinx.io.files.Path

// Preview1 has no modes, so [permissions] and [newMode] are not used.
internal actual fun createHeldFile(
    path: Path,
    permissions: Int?,
    newMode: Int,
): HeldFile {
    val oflags = OpenFlag.CREAT.bit or OpenFlag.EXCL.bit
    return DescriptorFile(path, openAt(path, oflags, Right.READ_AND_WRITE_FILE, fdflags = 0, follow = false))
}

/** A file held open as [fd], made at [path], which [moveTo] renames. */
private class DescriptorFile(
    private var path: Path,
    private var fd: Int,
) : HeldFile {
    private var closed = false

    override fun moveTo(target: Path) {
        renameOver(path, target)
        path = target
    }

    // Preview1 files have no modes.
    override fun setPermissions(bits: Int) = Unit

    override fun permissionBits(): Int? = null

    // The one position of a descriptor is shared by reads and writes, so each seeks to where it goes first.
    override fun sink(): RawSink = DescriptorSink(
        path,
        fd,
        beforeWrite = { seek(fd, path, offset = 0L, Whence.END) },
        onClose = {},
    )

    override fun source(): RawSource {
        var position = 0L
        return ChunkedSource(
            READ_CHUNK_BYTES,
            readOnce = { chunk, size ->
                seekTo(fd, path, position)
                val count = readSome(fd, path, chunk, size)
                position += count
                count
            },
            readInfo = { info() },
            onClose = {},
        )
    }

    override fun setModifiedTime(time: Instant) {
        val nanos = time.preview1Nanos(path)
        wasiCall(path) { fdFilestatSetTimes(fd, 0L, nanos, FstFlag.MTIM.bit) }
    }

    override fun sync() = wasiCall(path) { fdSync(fd) }

    override fun keepForReading() {
        val reading = openAt(path, oflags = 0, Right.READ_FILE, fdflags = 0, follow = false)
        val writing = fd
        fd = reading
        closeFd(writing, path)
    }

    override fun info(): FileInfo = statOf(fd, path).toFileInfo()

    override fun close() {
        if (closed) return
        closed = true
        closeFd(fd, path)
    }
}

/** WASI preview1's `whence`: what an `fd_seek` offset counts from. */
internal enum class Whence(val value: Int) {
    SET(0),
    CUR(1),
    END(2),
}

/** Moves the position of [fd], open on [path], to [offset] from [whence]. */
internal fun seek(
    fd: Int,
    path: Path,
    offset: Long,
    whence: Whence,
) {
    withScopedMemoryAllocator { allocator ->
        val position = allocator.allocate(Long.SIZE_BYTES)
        wasiCall(path) { fdSeek(fd, offset, whence.value, position.address.toInt()) }
    }
}

/** Moves the position of [fd], open on [path], to byte [offset] of the file. */
internal fun seekTo(
    fd: Int,
    path: Path,
    offset: Long,
) = seek(fd, path, offset, Whence.SET)
