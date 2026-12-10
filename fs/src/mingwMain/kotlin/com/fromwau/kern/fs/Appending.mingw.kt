@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.fs

import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.cValue
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.value
import kotlinx.io.files.Path
import platform.windows.DWORDVar
import platform.windows.ERROR_ACCESS_DENIED
import platform.windows.ERROR_FILE_NOT_FOUND
import platform.windows.ERROR_PATH_NOT_FOUND
import platform.windows.FILE_APPEND_DATA
import platform.windows.FILE_BEGIN
import platform.windows.FILE_READ_ATTRIBUTES
import platform.windows.FILE_READ_DATA
import platform.windows.FILE_STANDARD_INFO
import platform.windows.FILE_TYPE_DISK
import platform.windows.GetFileType
import platform.windows.HANDLE
import platform.windows.LARGE_INTEGER
import platform.windows.OPEN_ALWAYS
import com.fromwau.kern.fs.win32.kern_fs_CloseHandle as CloseHandle
import com.fromwau.kern.fs.win32.kern_fs_FlushFileBuffers as FlushFileBuffers
import com.fromwau.kern.fs.win32.kern_fs_ReadFile as ReadFile
import com.fromwau.kern.fs.win32.kern_fs_SetFilePointerEx as SetFilePointerEx

// FILE_APPEND_DATA without FILE_WRITE_DATA is Windows' append mode: every WriteFile lands at the end, whole. Read
// access lets lastByte read the open file; a file this process may only write is still appended to. Windows has no
// POSIX permissions, so [permissions] and [newMode] are ignored.
internal actual fun openAppendFile(
    path: Path,
    permissions: Int?,
    newMode: Int,
): Result<AppendFile, FileError> {
    val handle = openHandle(path, FILE_APPEND_DATA.convert<UInt>() or FILE_READ_DATA.convert<UInt>(), OPEN_ALWAYS)
        ?: if (lastWindowsError() == ERROR_ACCESS_DENIED.convert<UInt>()) {
            openHandle(path, FILE_APPEND_DATA.convert(), OPEN_ALWAYS)
        } else {
            null
        }
        ?: return Err(writeFailed(path, windowsFailure(lastWindowsError(), path)))
    if (GetFileType(handle) != FILE_TYPE_DISK.convert<UInt>()) {
        CloseHandle(handle)
        return Err(FileError.NotRegularFile(path, FileType.Other))
    }
    val identity = handle.fileKey() ?: run {
        val error = lastWindowsError()
        CloseHandle(handle)
        return Err(writeFailed(path, windowsFailure(error, path)))
    }
    return Ok(HandleAppendFile(path, handle, identity))
}

private class HandleAppendFile(
    override val path: Path,
    private val handle: HANDLE,
    private val opened: FileKey,
) : AppendFile {
    private var closed = false

    override fun append(bytes: ByteArray): EmptyResult<FileError> {
        if (closed) return Err(FileError.Closed(path))
        if (bytes.isEmpty()) return Ok(Unit)
        val unwritten = writeCounted(handle, bytes, path) ?: return Ok(Unit)
        return Err(appendFailed(path, unwritten.failure, unwritten.written))
    }

    override fun finish(): EmptyResult<FileError> {
        if (closed) return Err(FileError.Closed(path))
        closed = true
        val flushFailure = if (FlushFileBuffers(handle) == 0) windowsFailure(lastWindowsError(), path) else null
        val closeFailure = if (CloseHandle(handle) == 0) windowsFailure(lastWindowsError(), path) else null
        val failure = flushFailure ?: closeFailure ?: return Ok(Unit)
        return Err(writeFailed(path, failure))
    }

    // The handle shares delete access, so the file can be deleted while open.
    override fun state(): Result<AppendState, FileError> {
        if (closed) return Ok(AppendState.Closed)
        val deleted = handle.deleted() ?: return Err(inaccessible(path, windowsFailure(lastWindowsError(), path)))
        if (deleted) return Ok(AppendState.Deleted)
        val keyAtPath = when (val now = fileIdAt(path)) {
            is Lookup.Found -> now.id
            Lookup.Missing -> null
            is Lookup.Failed -> return Err(inaccessible(path, windowsFailure(now.code, path)))
        }
        return Ok(appendStateOf(deleted = false, keyAtPath, opened))
    }

    override fun lastByte(): Result<Byte?, FileError> {
        if (closed) return Err(FileError.Closed(path))
        while (true) {
            readLastByte()?.let { return it }
        }
    }

    /** The last byte of the file as one read finds it; null when the file shrank before the read, so none was there. */
    private fun readLastByte(): Result<Byte?, FileError>? = memScoped {
        val info = alloc<FILE_STANDARD_INFO>()
        if (!handle.readStandardInfo(info)) {
            return@memScoped Err(inaccessible(path, windowsFailure(lastWindowsError(), path)))
        }
        val length = info.EndOfFile.QuadPart
        if (length <= 0L) return@memScoped Ok(null)
        // Appends land at the end whatever the pointer says, so moving it for this read changes none of them.
        val end = cValue<LARGE_INTEGER> { QuadPart = length - 1 }
        if (SetFilePointerEx(handle, end, null, FILE_BEGIN.convert()) == 0) {
            return@memScoped Err(inaccessible(path, windowsFailure(lastWindowsError(), path)))
        }
        val byte = alloc<ByteVar>()
        val count = alloc<DWORDVar>()
        when {
            ReadFile(handle, byte.ptr, 1.convert(), count.ptr, null) == 0 ->
                Err(inaccessible(path, windowsFailure(lastWindowsError(), path)))
            // A synchronous read from past the end succeeds and finds nothing.
            count.value == 0u -> null
            else -> Ok(byte.value)
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        CloseHandle(handle)
    }
}

private sealed interface Lookup {
    data class Found(val id: FileKey) : Lookup

    data object Missing : Lookup

    /** Windows refused the lookup with the error [code]. */
    data class Failed(val code: UInt) : Lookup
}

/** What [path] names now: a file, nothing, or why it could not be looked up. */
private fun fileIdAt(path: Path): Lookup {
    // Attributes alone, shared every way, so this never blocks a writer, a reader or a rename; a folder opens too.
    val handle = openExisting(path, FILE_READ_ATTRIBUTES.convert())
    if (handle == null) {
        val error = lastWindowsError()
        val missing = error == ERROR_FILE_NOT_FOUND.convert<UInt>() || error == ERROR_PATH_NOT_FOUND.convert<UInt>()
        return if (missing) Lookup.Missing else Lookup.Failed(error)
    }
    try {
        return handle.fileKey()?.let { Lookup.Found(it) } ?: Lookup.Failed(lastWindowsError())
    } finally {
        CloseHandle(handle)
    }
}
