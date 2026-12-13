@file:OptIn(UnsafeWasmMemoryApi::class)

package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import kotlin.wasm.unsafe.UnsafeWasmMemoryApi
import kotlinx.io.files.Path

// Preview1 has no modes, so [permissions] and [newMode] are not used.
internal actual fun openAppendFile(
    path: Path,
    permissions: Int?,
    newMode: Int,
): Result<AppendFile, FileError> {
    val fd = try {
        openForAppending(path)
    } catch (e: Exception) {
        return Err(e.writeError(path))
    }
    val key = try {
        statOf(fd, path).fileKey()
    } catch (e: Exception) {
        closeQuietly(fd)
        return Err(writeFailed(path, e))
    }
    return Ok(DescriptorAppendFile(path, fd, key))
}

private fun openForAppending(path: Path): Int {
    val oflags = OpenFlag.CREAT.bit
    return try {
        // Read access lets lastByte read the open file; a file this process may only write is still appended to.
        openAt(path, oflags, Right.READ_AND_WRITE_FILE, FdFlag.APPEND.bit, follow = true)
    } catch (e: OsCallFailure) {
        if (e.ioCause != SystemCause.Denied) throw e
        openAt(path, oflags, Right.WRITE_FILE, FdFlag.APPEND.bit, follow = true)
    }
}

private class DescriptorAppendFile(
    override val path: Path,
    private val fd: Int,
    private val opened: FileKey,
) : AppendFile {
    private var closed = false

    override fun append(bytes: ByteArray): EmptyResult<FileError> {
        if (closed) return Err(FileError.Closed(path))
        var failure: OsCallFailure? = null
        val unwritten = writeEvery(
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
        ) ?: return Ok(Unit)
        return Err(appendFailed(path, unwritten.failure, unwritten.written))
    }

    override fun finish(): EmptyResult<FileError> {
        if (closed) return Err(FileError.Closed(path))
        closed = true
        val syncFailure = failureOf { wasiCall(path) { fdSync(fd) } }
        val closeFailure = failureOf { closeFd(fd, path) }
        val failure = syncFailure ?: closeFailure ?: return Ok(Unit)
        return Err(writeFailed(path, failure))
    }

    override fun state(): Result<AppendState, FileError> {
        if (closed) return Ok(AppendState.Closed)
        // The path before the open file, so a delete that took the name away also shows in the link count.
        val atPath = try {
            statAt(path, follow = true).fileKey()
        } catch (e: OsCallFailure) {
            if (e.ioCause == SystemCause.NotFound) null else return Err(inaccessible(path, e))
        }
        val info = try {
            statOf(fd, path)
        } catch (e: OsCallFailure) {
            return Err(inaccessible(path, e))
        }
        return Ok(appendStateOf(deleted = info.nlink == 0L, keyAtPath = atPath, opened))
    }

    override fun lastByte(): Result<Byte?, FileError> {
        if (closed) return Err(FileError.Closed(path))
        return try {
            val size = statOf(fd, path).size
            if (size <= 0L) return Ok(null)
            seekTo(fd, path, size - 1)
            val chunk = ByteArray(1)
            when (readSome(fd, path, chunk, 1)) {
                1 -> Ok(chunk[0])
                // Shrunk since the size was read: no call failed, so there is nothing to say about it.
                else -> Err(inaccessible(path, failure = null))
            }
        } catch (e: OsCallFailure) {
            Err(inaccessible(path, e))
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        closeQuietly(fd)
    }
}

private inline fun failureOf(call: () -> Unit): Exception? = try {
    call()
    null
} catch (e: OsCallFailure) {
    e
}
