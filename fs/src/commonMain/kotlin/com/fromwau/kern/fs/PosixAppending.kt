package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.map

/** [openAppendFile] of what this names. */
internal fun Opening.openAppend(
    permissions: Int?,
    newMode: Int,
): Result<AppendFile, FileError> {
    var readRefused: OsCallFailure? = null
    val opened = try {
        openForAppending(permissions, newMode, onReadRefused = { readRefused = it })
    } catch (e: Exception) {
        return Err(e.writeError(path))
    }
    val descriptor = when (val moved = aboveStandardStreams(opened)) {
        is Result.Success -> moved.value
        is Result.Error -> return moved
    }
    return when (val status = calls.statusOf(descriptor)) {
        is Answer.Given -> Ok(PosixAppendFile(calls, path, descriptor, status.value.key, readRefused))
        is Answer.Failed -> {
            calls.close(descriptor)
            Err(writeFailed(path, failure(status.errno)))
        }
    }
}

/**
 * Opens the file to append to, creating it with [permissions] when given, which a file already there gets too, and
 * with [newMode] otherwise. [onReadRefused] is told why the file is open for writing alone, where it is.
 */
private fun Opening.openForAppending(
    permissions: Int?,
    newMode: Int,
    onReadRefused: (OsCallFailure) -> Unit,
): Int = openWithMode(permissions, newMode) { creationMode ->
    val flags = calls.openFlags
    try {
        // Read access lets lastByte read the open file; a file this process may only write is still appended to.
        openRegularFile(flags.readWrite or flags.append or flags.create, creationMode)
    } catch (e: OsCallFailure) {
        if (e.ioCause != SystemCause.Denied) throw e
        openRegularFile(flags.writeOnly or flags.append or flags.create, creationMode).also { onReadRefused(e) }
    }
}

private const val STANDARD_ERROR = 2

/**
 * Moves [descriptor] above 0, 1 and 2, or answers why it could not. With standard output or error closed, `open`
 * hands out that number, and every console line would land in the file.
 */
private fun Opening.aboveStandardStreams(descriptor: Int): Result<Int, FileError> {
    if (descriptor > STANDARD_ERROR) return Ok(descriptor)
    val moved = calls.copyFrom(descriptor, least = STANDARD_ERROR + 1)
    calls.close(descriptor)
    return if (moved < 0) Err(writeFailed(path, failure(-moved))) else Ok(moved)
}

private class PosixAppendFile(
    private val calls: PosixCalls,
    override val path: Path,
    private val descriptor: Int,
    private val opened: FileKey,
    private val readRefused: OsCallFailure?,
) : AppendFile, AccessedFile {
    private var closed = false

    override fun readAccess(): FileAccess? {
        if (closed) return null
        val status = calls.statusOf(descriptor).orNull() ?: return null
        return FileAccess(Permissions(status.mode and PERMISSION_BITS), status.group, calls.accessListOf(descriptor))
    }

    override fun changeGroup(group: Int): Boolean = !closed && calls.changeGroup(descriptor, group) == 0

    override fun changePermissions(bits: Int) {
        if (closed) return
        val _ = calls.setPermissions(descriptor, bits)
    }

    override fun append(bytes: ByteArray): EmptyResult<FileError> {
        if (closed) return Err(FileError.Closed(path))
        val unwritten = calls.writeAll(descriptor, bytes, path) ?: return Ok(Unit)
        return Err(appendFailed(path, unwritten.failure, unwritten.written))
    }

    override fun finish(): EmptyResult<FileError> {
        if (closed) return Err(FileError.Closed(path))
        closed = true
        val syncFailure = calls.failureOrNull(calls.sync(descriptor), path)
        val closeFailure = calls.failureOrNull(calls.tryClose(descriptor), path)
        val failure = syncFailure ?: closeFailure ?: return Ok(Unit)
        return Err(writeFailed(path, failure))
    }

    override fun state(): Result<AppendState, FileError> {
        if (closed) return Ok(AppendState.Closed)
        // The path before the open file, so a delete that took the name away also shows in the link count.
        val atPath = when (val looked = calls.statusAt(calls.workingDirectory, path.toOsString(), followLast = true)) {
            is Answer.Given -> looked.value.key
            is Answer.Failed -> {
                val failure = calls.failure(looked.errno, about = path)
                if (failure.ioCause != SystemCause.NotFound) return Err(inaccessible(path, failure))
                null
            }
        }
        return status().map { appendStateOf(deleted = it.links == 0, keyAtPath = atPath, opened) }
    }

    private fun status(): Result<PosixStatus, FileError> = when (val status = calls.statusOf(descriptor)) {
        is Answer.Given -> Ok(status.value)
        is Answer.Failed -> Err(inaccessible(path, calls.failure(status.errno, about = path)))
    }

    override fun lastByte(): Result<Byte?, FileError> {
        if (closed) return Err(FileError.Closed(path))
        readRefused?.let { return Err(inaccessible(path, it)) }
        val size = when (val status = status()) {
            is Result.Success -> status.value.size
            is Result.Error -> return status
        }
        if (size <= 0L) return Ok(null)
        val last = ByteArray(1)
        val count = calls.read(descriptor, last, size = 1, from = size - 1)
        return when {
            count > 0 -> Ok(last[0])
            // Shrunk since the size was read: no call failed, so there is no errno to say why.
            count == 0 -> Err(inaccessible(path, failure = null))
            else -> Err(inaccessible(path, calls.failure(-count, about = path)))
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        calls.close(descriptor)
    }
}
