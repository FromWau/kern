package com.fromwau.kern.fs

import com.fromwau.kern.text.InternalKernApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import kotlinx.io.Buffer
import kotlinx.io.RawSink
import kotlinx.io.RawSource
import kotlinx.io.files.Path
import kotlinx.io.readByteArray
import platform.windows.CREATE_NEW
import platform.windows.DWORDVar
import platform.windows.FILE_APPEND_DATA
import platform.windows.FILE_READ_ATTRIBUTES
import platform.windows.FILE_TYPE_DISK
import platform.windows.FILE_WRITE_ATTRIBUTES
import platform.windows.GENERIC_READ
import platform.windows.GENERIC_WRITE
import platform.windows.GetFileType
import platform.windows.HANDLE
import platform.windows.OPEN_ALWAYS
import platform.windows.OPEN_EXISTING
import kotlin.time.Instant
import com.fromwau.kern.fs.win32.kern_fs_CloseHandle as CloseHandle
import com.fromwau.kern.fs.win32.kern_fs_ReadFile as ReadFile
import com.fromwau.kern.fs.win32.kern_fs_SetEndOfFile as SetEndOfFile

// A link is followed whatever followLinks says, as by the sink. Unverified on Windows.
@OptIn(ExperimentalForeignApi::class)
internal actual fun openFileSource(
    path: Path,
    followLinks: Boolean,
    streams: Boolean,
): FileSource {
    refuseNotRegular(path, streams)
    val access = GENERIC_READ.convert<UInt>() or FILE_READ_ATTRIBUTES.convert<UInt>()
    val handle = openHandle(path, access, OPEN_EXISTING) ?: throw windowsFailure(lastWindowsError(), path)
    return HandleSource(path, handle)
}

/**
 * Throws [NotRegularFileFailure] for anything at [path] but a regular file or, with [streams], a character device or
 * pipe. CreateFileW opens a device or pipe as readily as a file, so the type is looked up first; one that cannot be
 * looked up is left to the open to answer.
 */
private fun refuseNotRegular(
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

@OptIn(ExperimentalForeignApi::class)
private class HandleSource(
    private val path: Path,
    private val handle: HANDLE,
) : FileSource {
    private val chunk = ByteArray(READ_CHUNK)
    private var closed = false

    override fun readAtMostTo(
        sink: Buffer,
        byteCount: Long,
    ): Long {
        require(byteCount >= 0L) { "byteCount: $byteCount" }
        check(!closed) { "closed" }
        if (byteCount == 0L) return 0L
        val wanted = minOf(byteCount, chunk.size.toLong()).toInt()
        val read = memScoped {
            val count = alloc<DWORDVar>()
            val done = chunk.usePinned { ReadFile(handle, it.addressOf(0), wanted.convert(), count.ptr, null) }
            if (done == 0) throw windowsFailure(lastWindowsError(), path)
            count.value.toInt()
        }
        if (read == 0) return -1L
        sink.write(chunk, 0, read)
        return read.toLong()
    }

    override fun info(): FileInfo = handleInfo(handle, path)

    override fun close() {
        if (closed) return
        closed = true
        CloseHandle(handle)
    }
}

private const val READ_CHUNK = 64 * 1024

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
    val refusal = when {
        GetFileType(handle) != FILE_TYPE_DISK.convert<UInt>() ->
            NotRegularFileFailure(streamTypeOf(handle) ?: FileType.Other)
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

    @OptIn(InternalKernApi::class)
    override fun setModifiedTime(time: Instant) = setLastModified(path, time)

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

// A Windows file has no POSIX mode to be created with, and each call but info opens it again, which a read-only one
// refuses.
@OptIn(ExperimentalForeignApi::class)
internal actual fun createHeldFile(
    path: Path,
    permissions: Int?,
    newMode: Int,
): HeldFile {
    // Held for its attributes alone and shared every way, so the opens, renames and removals by path all still work.
    val handle = openHandle(path, FILE_READ_ATTRIBUTES.convert(), CREATE_NEW)
        ?: throw windowsFailure(lastWindowsError(), path)
    return PathFile(path, handle)
}

// Each call but info opens the file again by its path, so the held handle stays one for attributes alone.
@OptIn(ExperimentalForeignApi::class)
private class PathFile(
    private var path: Path,
    private val handle: HANDLE,
) : HeldFile {
    private var closed = false

    override fun moveTo(target: Path) {
        fileCalls.move(path, target)
        path = target
    }

    override fun setPermissions(bits: Int) = setFilePermissions(path, bits)

    override fun sink(): RawSink = openFileSink(path, append = true)

    override fun source(): RawSource = openFileSource(path)

    @OptIn(InternalKernApi::class)
    override fun setModifiedTime(time: Instant) = setLastModified(path, time)

    override fun sync() {
        syncFile(path)?.let { throw it }
    }

    // A watcher on Windows is told of the writes, not of a close.
    override fun keepForReading() = Unit

    override fun info(): FileInfo = handleInfo(handle, path)

    override fun close() {
        if (closed) return
        closed = true
        CloseHandle(handle)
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
