@file:OptIn(UnsafeWasmMemoryApi::class, ExperimentalWasmInterop::class)

package com.fromwau.kern.fs

import com.fromwau.kern.host.Errno
import com.fromwau.kern.path.Path
import kotlin.time.Instant
import kotlin.wasm.ExperimentalWasmInterop
import kotlin.wasm.unsafe.UnsafeWasmMemoryApi
import kotlin.wasm.unsafe.withScopedMemoryAllocator
import kotlinx.io.IOException
import kotlinx.io.RawSink
import kotlinx.io.RawSource

// Preview1 has no modes, so [permissions] and [newMode] are not used.
internal actual fun createHeldFile(
    path: Path,
    permissions: Int?,
    newMode: Int,
): HeldFile {
    val oflags = OpenFlag.CREAT.bit or OpenFlag.EXCL.bit
    return DescriptorFile(path, openAt(path, oflags, Right.READ_AND_WRITE_FILE, fdflags = 0, follow = false))
}

/** A file held open as [fd], made at [path], which [moveTo] renames through [rename]. */
internal class DescriptorFile(
    private var path: Path,
    private var fd: Int,
    private val rename: (from: Path, to: Path) -> Unit = ::renameOver,
) : HeldFile {
    private var closed = false
    private var rights = Right.READ_AND_WRITE_FILE

    override fun moveTo(target: Path) {
        try {
            rename(path, target)
        } catch (e: OsCallFailure) {
            // wasmtime on Windows opens a file without FILE_SHARE_DELETE, so it cannot be renamed while held open.
            if (e.errno != Errno.EACCES.wasi) throw e
            moveClosed(target)
        }
        path = target
    }

    /**
     * Closes the file, renames it to [target] and opens it there again, failing when another file is there by then. A
     * rename that fails holds the file again where it was; a file that cannot be held again fails every later call.
     */
    private fun moveClosed(target: Path) {
        val key = statOf(fd, path).fileKey()
        closed = true
        closeFd(fd, path)
        // WASI hands a closed number to the next file opened, so a stale one would read and write that file.
        fd = NO_FD
        try {
            rename(path, target)
        } catch (e: Exception) {
            try {
                reopen(path, key)
            } catch (notReopened: Exception) {
                notReopened.addSuppressed(e)
                throw notReopened
            }
            throw e
        }
        reopen(target, key)
    }

    /** Holds the file at [at] again, with the rights it had, failing when the file there is not the one of [key]. */
    private fun reopen(
        at: Path,
        key: FileKey,
    ) {
        val reopened = openAt(at, oflags = 0, rights, fdflags = 0, follow = false)
        val same = try {
            statOf(reopened, at).fileKey() == key
        } catch (e: Exception) {
            closeQuietly(reopened)
            throw e
        }
        if (!same) {
            closeQuietly(reopened)
            throw HeldFileSwapped(at)
        }
        fd = reopened
        closed = false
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

    override fun setModifiedTime(time: Instant) = setModifiedTimeOf(fd, path, time)

    override fun sync() = wasiCall(path) { fdSync(fd) }

    override fun keepForReading() {
        val reading = openAt(path, oflags = 0, Right.READ_FILE, fdflags = 0, follow = false)
        val writing = fd
        fd = reading
        rights = Right.READ_FILE
        closeFd(writing, path)
    }

    override fun info(): FileInfo = statOf(fd, path).toFileInfo()

    override fun close() {
        if (closed) return
        closed = true
        closeFd(fd, path)
    }
}

/** The file a held file was renamed to is no longer the one kern held when it opened that name again. */
internal class HeldFileSwapped(path: Path) : IOException("$path is no longer the file renamed there")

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

/** A descriptor number WASI never hands out, so a call through it fails with EBADF. */
private const val NO_FD = -1
