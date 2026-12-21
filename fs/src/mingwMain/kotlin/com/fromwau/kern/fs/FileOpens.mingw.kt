package com.fromwau.kern.fs

import com.fromwau.kern.path.Path
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.cValue
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import kotlinx.io.Buffer
import kotlinx.io.RawSink
import kotlinx.io.RawSource
import kotlinx.io.readByteArray
import platform.windows.CREATE_NEW
import platform.windows.DWORDVar
import platform.windows.ERROR_ACCESS_DENIED
import platform.windows.ERROR_BROKEN_PIPE
import platform.windows.ERROR_INVALID_NAME
import platform.windows.FILE_APPEND_DATA
import platform.windows.FILE_BEGIN
import platform.windows.FILE_READ_ATTRIBUTES
import platform.windows.FILE_TYPE_DISK
import platform.windows.FILE_WRITE_ATTRIBUTES
import platform.windows.GENERIC_READ
import platform.windows.GENERIC_WRITE
import platform.windows.GetFileType
import platform.windows.HANDLE
import platform.windows.LARGE_INTEGER
import platform.windows.OPEN_ALWAYS
import platform.windows.OPEN_EXISTING
import kotlin.time.Instant
import com.fromwau.kern.fs.win32.kern_fs_CloseHandle as CloseHandle
import com.fromwau.kern.fs.win32.kern_fs_FlushFileBuffers as FlushFileBuffers
import com.fromwau.kern.fs.win32.kern_fs_ReadFile as ReadFile
import com.fromwau.kern.fs.win32.kern_fs_SetEndOfFile as SetEndOfFile
import com.fromwau.kern.fs.win32.kern_fs_SetFilePointerEx as SetFilePointerEx

// A link is followed whatever followLinks says, as by the sink. Unverified on Windows.
@OptIn(ExperimentalForeignApi::class)
internal actual fun openFileSource(
    path: Path,
    followLinks: Boolean,
    streams: Boolean,
): FileSource {
    val access = GENERIC_READ.convert<UInt>() or FILE_READ_ATTRIBUTES.convert<UInt>()
    val handle = openHandle(path, access, OPEN_EXISTING) ?: run {
        val error = lastWindowsError()
        // A folder opens only with backup semantics, so a refusal is looked into, as is a folder named with a trailing
        // separator, which Windows refuses as an invalid name. Not before the open: a lookup opens what it looks at,
        // and an open of a named pipe takes one of its server's instances.
        val folderRefused = error == ERROR_ACCESS_DENIED.convert<UInt>() ||
            error == ERROR_INVALID_NAME.convert<UInt>() && path.hasTrailingSeparator
        if (folderRefused) refuseNotRegularAt(path, streams)
        throw windowsFailure(error, path)
    }
    val type = handleTypeOf(handle)
    if (!type.isReadable(streams)) {
        CloseHandle(handle)
        throw NotRegularFileFailure(type)
    }
    return handleSource(handle, path) { CloseHandle(handle) }
}

/** A source reading the file open as [handle] from where its pointer is, [path] named in failures; [onClose] once. */
@OptIn(ExperimentalForeignApi::class)
private fun handleSource(
    handle: HANDLE,
    path: Path,
    onClose: () -> Unit,
): FileSource = ChunkedSource(
    READ_CHUNK_BYTES,
    readOnce = { chunk, size ->
        memScoped {
            val count = alloc<DWORDVar>()
            val done = chunk.usePinned { ReadFile(handle, it.addressOf(0), size.convert(), count.ptr, null) }
            val error = if (done == 0) lastWindowsError() else 0u
            when {
                done != 0 -> count.value.toInt()
                // A pipe whose writing end has closed, Windows' end of input, as Rust reads it too.
                error == ERROR_BROKEN_PIPE.convert<UInt>() -> 0
                else -> throw windowsFailure(error, path)
            }
        }
    },
    readInfo = { handleInfo(handle, path) },
    onClose = onClose,
)

/** What `GetFileType` says the file open as [handle] is: a disk file is [FileType.Regular]. */
@OptIn(ExperimentalForeignApi::class)
private fun handleTypeOf(handle: HANDLE): FileType = when (GetFileType(handle)) {
    FILE_TYPE_DISK.convert<UInt>() -> FileType.Regular
    else -> streamTypeOf(handle) ?: FileType.Other
}

/**
 * Throws [NotRegularFileFailure] when what is at [path] is no regular file or, with [streams], character device or
 * pipe; one that cannot be looked up is left to the open's own refusal.
 */
private fun refuseNotRegularAt(
    path: Path,
    streams: Boolean,
) {
    val type = try {
        fileInfoAt(path).type
    } catch (_: Exception) {
        return
    }
    if (type.isReadable(streams)) return
    throw NotRegularFileFailure(type)
}

// Of the permissions, a Windows file carries only whether it is read-only, which would refuse the content, so they
// are set once the sink is closed. A link is followed whatever followLinks says. Unverified on Windows.
@OptIn(ExperimentalForeignApi::class)
internal actual fun openFileSink(
    path: Path,
    append: Boolean,
    permissions: Int?,
    followLinks: Boolean,
    newMode: Int,
): FileSink {
    // FILE_APPEND_DATA without FILE_WRITE_DATA puts every write at the end, as Appending does.
    val writing = if (append) FILE_APPEND_DATA.convert<UInt>() else GENERIC_WRITE.convert<UInt>()
    val access = writing or FILE_READ_ATTRIBUTES.convert<UInt>() or FILE_WRITE_ATTRIBUTES.convert<UInt>()
    val handle = openHandle(path, access, OPEN_ALWAYS) ?: throw windowsFailure(lastWindowsError(), path)
    val type = handleTypeOf(handle)
    val refusal = when {
        type != FileType.Regular -> NotRegularFileFailure(type)
        !append && SetEndOfFile(handle) == 0 -> windowsFailure(lastWindowsError(), path)
        else -> null
    }
    if (refusal != null) {
        CloseHandle(handle)
        throw refusal
    }
    return HandleSink(path, handle, permissions)
}

@OptIn(ExperimentalForeignApi::class)
private class HandleSink(
    private val path: Path,
    private val handle: HANDLE,
    private val permissions: Int?,
) : FileSink {
    private var closed = false

    override fun write(
        source: Buffer,
        byteCount: Long,
    ) {
        require(byteCount >= 0L) { "byteCount: $byteCount" }
        check(!closed) { "closed" }
        writeFully(handle, source.readByteArray(byteCount.toInt()), path)?.let { throw it }
    }

    override fun setModifiedTime(time: Instant) = writeLastModified(path, time)

    override fun permissionBits(): Int? = permissionBits(path)

    override fun setPermissions(bits: Int) = setFilePermissions(path, bits)

    override fun info(): FileInfo = handleInfo(handle, path)

    // Every write goes straight to the handle, so nothing is held back to flush.
    override fun flush() = Unit

    override fun close() {
        if (closed) return
        closed = true
        CloseHandle(handle)
        permissions?.let { setFilePermissions(path, it) }
    }
}

// A Windows file has no POSIX mode to be created with.
@OptIn(ExperimentalForeignApi::class)
internal actual fun createHeldFile(
    path: Path,
    permissions: Int?,
    newMode: Int,
): HeldFile {
    // Shared every way, so the opens, renames and removals by path all still work.
    val access = GENERIC_READ.convert<UInt>() or GENERIC_WRITE.convert<UInt>()
    val handle = openHandle(path, access, CREATE_NEW) ?: throw windowsFailure(lastWindowsError(), path)
    return HandleFile(path, handle)
}

/**
 * Reads, syncs and reads info through the held handle, as other platforms do through their descriptor, so they still
 * reach the file once its name is gone; the sink and the attributes go by its path. The opens by path would be refused
 * once the file is read-only, so a mode without the owner's write bit is held back until the content is in: set once
 * the file is synced, kept for reading, moved or closed, whichever comes first.
 */
@OptIn(ExperimentalForeignApi::class)
private class HandleFile(
    private var path: Path,
    private val handle: HANDLE,
) : HeldFile {
    private var closed = false
    private var readOnlyHeldBack: Int? = null

    override fun moveTo(target: Path) {
        fileCalls.move(path, target)
        path = target
        setHeldBackMode()
    }

    override fun setPermissions(bits: Int) {
        readOnlyHeldBack = bits.takeIf { WindowsAttribute.READONLY.isIn(windowsAttributesFor(0u, it)) }
        if (readOnlyHeldBack == null) setFilePermissions(path, bits)
    }

    override fun permissionBits(): Int? = readOnlyHeldBack ?: permissionBits(path)

    private fun setHeldBackMode() {
        val bits = readOnlyHeldBack ?: return
        setFilePermissions(path, bits)
        readOnlyHeldBack = null
    }

    override fun sink(): RawSink = openFileSink(path, append = true)

    override fun source(): RawSource {
        if (SetFilePointerEx(handle, cValue<LARGE_INTEGER> { QuadPart = 0 }, null, FILE_BEGIN.convert()) == 0) {
            throw windowsFailure(lastWindowsError(), path)
        }
        return handleSource(handle, path) {}
    }

    override fun setModifiedTime(time: Instant) = writeLastModified(path, time)

    override fun sync() {
        if (FlushFileBuffers(handle) == 0) throw windowsFailure(lastWindowsError(), path)
        setHeldBackMode()
    }

    // A watcher on Windows is told of the writes, not of a close.
    override fun keepForReading() = setHeldBackMode()

    override fun info(): FileInfo = handleInfo(handle, path)

    override fun close() {
        if (closed) return
        closed = true
        try {
            setHeldBackMode()
        } finally {
            CloseHandle(handle)
        }
    }
}

// An open that writes nothing leaves the last write time as it was, which is all a watcher on Windows is told of.
internal actual fun checkWritable(path: Path) {
    openFileSink(path, append = true).close()
}

internal actual fun renameOver(
    from: Path,
    to: Path,
) = fileCalls.move(from, to)
