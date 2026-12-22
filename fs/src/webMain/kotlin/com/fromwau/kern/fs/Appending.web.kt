@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.copyInto
import com.fromwau.kern.path.toNodeBuffer
import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result

internal actual fun openAppendFile(
    path: Path,
    target: WriteTarget,
    permissions: Int?,
    newMode: Int,
): Result<AppendFile, FileError> {
    val fd = try {
        openForAppending(path, target, permissions, newMode)
    } catch (e: Exception) {
        return Err(e.writeError(path))
    }
    val key = try {
        fileInfoKey(fd, path)
    } catch (e: Exception) {
        closeQuietly(fd)
        return Err(writeFailed(path, e))
    }
    return Ok(DescriptorAppendFile(path, fd, key))
}

/**
 * Opens [path] where [target] says it lands to append to, creating it with [permissions] when given, which a file
 * already there gets too.
 */
private fun openForAppending(
    path: Path,
    target: WriteTarget,
    permissions: Int?,
    newMode: Int,
): Int {
    val constants = nodeFs.constants
    val flags = constants.O_APPEND or constants.O_CREAT
    val creationMode = permissions ?: newMode
    val fd = try {
        // Read access lets lastByte read the open file; a file this process may only write is still appended to.
        openNodeFile(path, flags or constants.O_RDWR, creationMode, target.followLinks, at = target.path)
    } catch (e: OsCallFailure) {
        if (e.ioCause != SystemCause.Denied) throw e
        openNodeFile(path, flags or constants.O_WRONLY, creationMode, target.followLinks, at = target.path)
    }
    return fd.withNodePermissions(path, permissions)
}

private fun fileInfoKey(
    fd: Int,
    path: Path,
): FileKey = nodeCall(path) { nodeFs.fstatSync(fd, bigintStats) }.fileKey()

private class DescriptorAppendFile(
    override val path: Path,
    private val fd: Int,
    private val opened: FileKey,
) : AppendFile {
    private var closed = false

    override fun append(bytes: ByteArray): EmptyResult<FileError> {
        if (closed) return Err(FileError.Closed(path))
        val buffer = bytes.toNodeBuffer()
        val unwritten = writeEvery(
            bytes.size,
            path,
            writeOnce = { offset, left -> nodeCall(path) { nodeFs.writeSync(fd, buffer, offset, left) }.toLong() },
            failed = { null },
        ) ?: return Ok(Unit)
        return Err(appendFailed(path, unwritten.failure, unwritten.written))
    }

    override fun finish(): EmptyResult<FileError> {
        if (closed) return Err(FileError.Closed(path))
        closed = true
        val syncFailure = failureOrNull { nodeCall(path) { nodeFs.fsyncSync(fd) } }
        val closeFailure = failureOrNull { closeNodeFile(fd, path) }
        val failure = syncFailure ?: closeFailure ?: return Ok(Unit)
        return Err(writeFailed(path, failure))
    }

    override fun state(): Result<AppendState, FileError> {
        if (closed) return Ok(AppendState.Closed)
        // The path before the open file, so a delete that took the name away also shows in the link count.
        val atPath = try {
            nodeCall(path) { nodeFs.statSync(path.toNodeBuffer(), bigintStats) }.fileKey()
        } catch (e: Exception) {
            if (e is OsCallFailure && e.ioCause == SystemCause.NotFound) null else return Err(inaccessible(path, e))
        }
        val info = try {
            nodeCall(path) { nodeFs.fstatSync(fd, bigintStats) }
        } catch (e: Exception) {
            return Err(inaccessible(path, e))
        }
        return Ok(appendStateOf(deleted = info.nlink.toLongBits() == 0L, keyAtPath = atPath, opened))
    }

    override fun lastByte(): Result<Byte?, FileError> {
        if (closed) return Err(FileError.Closed(path))
        return try {
            val size = nodeCall(path) { nodeFs.fstatSync(fd, bigintStats) }.size.toLongBits()
            if (size <= 0L) return Ok(null)
            val buffer = allocateNodeBuffer(1)
            when (nodeCall(path) { nodeFs.readAtSync(fd, buffer, 1, (size - 1).toDouble()) }) {
                1 -> Ok(ByteArray(1).also { buffer.copyInto(it, 0, 1) }[0])
                // Shrunk since the size was read: no call failed, so there is nothing to say about it.
                else -> Err(inaccessible(path, failure = null))
            }
        } catch (e: Exception) {
            Err(inaccessible(path, e))
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        closeQuietly(fd)
    }
}
