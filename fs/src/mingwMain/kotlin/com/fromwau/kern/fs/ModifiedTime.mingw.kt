package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.text.InternalKernApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.sizeOf
import kotlinx.io.files.Path
import platform.windows.BY_HANDLE_FILE_INFORMATION
import platform.windows.FILETIME
import platform.windows.FILE_ATTRIBUTE_DIRECTORY
import platform.windows.FILE_ATTRIBUTE_REPARSE_POINT
import platform.windows.FILE_ATTRIBUTE_TAG_INFO
import platform.windows.FILE_BASIC_INFO
import platform.windows.FILE_FLAG_BACKUP_SEMANTICS
import platform.windows.FILE_FLAG_OPEN_REPARSE_POINT
import platform.windows.FILE_READ_ATTRIBUTES
import platform.windows.FILE_TYPE_CHAR
import platform.windows.FILE_TYPE_PIPE
import platform.windows.FILE_WRITE_ATTRIBUTES
import platform.windows.GetFileType
import platform.windows.HANDLE
import platform.windows.OPEN_EXISTING
import platform.windows.WIN32_FILE_ATTRIBUTE_DATA
import platform.windows._FILE_INFO_BY_HANDLE_CLASS.FileAttributeTagInfo
import platform.windows._FILE_INFO_BY_HANDLE_CLASS.FileBasicInfo
import platform.windows._GET_FILEEX_INFO_LEVELS
import kotlin.time.Instant
import com.fromwau.kern.fs.win32.kern_fs_CloseHandle as CloseHandle
import com.fromwau.kern.fs.win32.kern_fs_GetFileAttributesExW as GetFileAttributesExW
import com.fromwau.kern.fs.win32.kern_fs_GetFileInformationByHandle as GetFileInformationByHandle
import com.fromwau.kern.fs.win32.kern_fs_GetFileInformationByHandleEx as GetFileInformationByHandleEx
import com.fromwau.kern.fs.win32.kern_fs_SetFileTime as SetFileTime

// FILETIME counts 100-nanosecond ticks since 1601-01-01, this many before the Unix epoch.
private const val TICKS_TO_UNIX_EPOCH = 116_444_736_000_000_000L
private const val TICKS_PER_SECOND = 10_000_000L
private const val NANOS_PER_TICK = 100L

// FILETIME zero, Windows' own "no time", for a device or pipe that keeps none.
private val NO_TIME = Instant.fromEpochSeconds(-TICKS_TO_UNIX_EPOCH / TICKS_PER_SECOND)

internal actual fun fileInfoAt(path: Path): FileInfo = attributeInfoAt(path, ownType = false)

// Unverified on Windows, as ownFileTypeAt is.
internal actual fun ownFileInfoAt(path: Path): FileInfo = attributeInfoAt(path, ownType = true)

/**
 * The info of what is at [path], read through a handle opened for its attributes alone, a reparse point there typed
 * [FileType.Symlink] and described itself with [ownType]. Unverified on Windows.
 */
@OptIn(ExperimentalForeignApi::class)
private fun attributeInfoAt(
    path: Path,
    ownType: Boolean,
): FileInfo {
    val linkFlag = if (ownType) FILE_FLAG_OPEN_REPARSE_POINT else 0
    val flags = (FILE_FLAG_BACKUP_SEMANTICS or linkFlag).convert<UInt>()
    val handle = openHandle(path, FILE_READ_ATTRIBUTES.convert(), OPEN_EXISTING, flags)
        ?: throw windowsFailure(lastWindowsError(), path)
    try {
        return handleInfo(handle, path, ownType)
    } finally {
        CloseHandle(handle)
    }
}

/**
 * The info of the file open as [handle], at [path], a reparse point typed [FileType.Symlink] with [ownType], and a
 * character device or pipe typed as `GetFileType` says. A Windows file has no mode beyond the read-only flag and no
 * owner this reads, so those stay null, as does [FileInfo.changedAt] on a file system that keeps no change time, such
 * as FAT. Unverified on Windows.
 */
@OptIn(ExperimentalForeignApi::class)
internal fun handleInfo(
    handle: HANDLE,
    path: Path,
    ownType: Boolean = false,
): FileInfo = memScoped {
    val streamType = streamTypeOf(handle)
    val data = alloc<BY_HANDLE_FILE_INFORMATION>()
    if (GetFileInformationByHandle(handle, data.ptr) == 0) {
        if (streamType != null) return@memScoped streamInfo(streamType)
        throw windowsFailure(lastWindowsError(), path)
    }
    FileInfo(
        type = streamType ?: typeOfAttributes(data.dwFileAttributes, ownType) { handle.isNameSurrogate(path) },
        size = data.nFileSizeHigh.toLong() shl 32 or data.nFileSizeLow.toLong(),
        modifiedAt = data.ftLastWriteTime.toInstant(),
        changedAt = changeTimeOf(handle),
        permissions = null,
        ownedByMe = null,
        links = data.nNumberOfLinks.toInt(),
    )
}

/** When the file open as [handle] last changed in content or metadata; null where Windows gives no such time. */
@OptIn(ExperimentalForeignApi::class)
private fun changeTimeOf(handle: HANDLE): Instant? = memScoped {
    val basic = alloc<FILE_BASIC_INFO>()
    val read = GetFileInformationByHandleEx(handle, FileBasicInfo, basic.ptr, sizeOf<FILE_BASIC_INFO>().convert())
    val ticks = basic.ChangeTime.QuadPart
    if (read == 0 || ticks == 0L) null else ticksToInstant(ticks)
}

// Unverified on Windows: the attributes are the link's own, and a device the attributes cannot tell from a file is
// Regular.
@OptIn(ExperimentalForeignApi::class, InternalKernApi::class)
internal actual fun ownFileTypeAt(path: Path): FileType? = memScoped {
    val data = alloc<WIN32_FILE_ATTRIBUTE_DATA>()
    if (GetFileAttributesExW(path.windowsName(), _GET_FILEEX_INFO_LEVELS.GetFileExInfoStandard, data.ptr) == 0) {
        val code = lastWindowsError()
        if (SystemCause.ofWindowsError(code) == SystemCause.NotFound) return@memScoped null
        throw windowsFailure(code, path)
    }
    typeOfAttributes(data.dwFileAttributes, ownType = true) { isNameSurrogateAt(path) }
}

/**
 * The type an entry's [attributes] give, with [ownType] a reparse point that [isLink] says stands for another entry
 * typed [FileType.Symlink].
 */
@OptIn(ExperimentalForeignApi::class)
private fun typeOfAttributes(
    attributes: UInt,
    ownType: Boolean,
    isLink: () -> Boolean,
): FileType = when {
    ownType && attributes and FILE_ATTRIBUTE_REPARSE_POINT.convert() != 0u && isLink() -> FileType.Symlink
    attributes and FILE_ATTRIBUTE_DIRECTORY.convert() != 0u -> FileType.Directory
    else -> FileType.Regular
}

/**
 * Whether the reparse point at [path] itself stands for another entry, as a symlink and a junction do, rather than
 * holding the data of a file or folder, as a cloud placeholder or a deduplicated file does; throws why it cannot tell.
 */
@OptIn(ExperimentalForeignApi::class)
internal fun isNameSurrogateAt(path: Path): Boolean {
    val handle = openHandle(path, FILE_READ_ATTRIBUTES.convert(), OPEN_EXISTING, ENTRY_ITSELF.convert())
        ?: throw windowsFailure(lastWindowsError(), path)
    try {
        return handle.isNameSurrogate(path)
    } finally {
        CloseHandle(handle)
    }
}

/** [isNameSurrogateAt] for the reparse point open as this handle, at [path]. */
@OptIn(ExperimentalForeignApi::class)
private fun HANDLE.isNameSurrogate(path: Path): Boolean = memScoped {
    val info = alloc<FILE_ATTRIBUTE_TAG_INFO>()
    val size = sizeOf<FILE_ATTRIBUTE_TAG_INFO>().convert<UInt>()
    if (GetFileInformationByHandleEx(this@isNameSurrogate, FileAttributeTagInfo, info.ptr, size) == 0) {
        throw windowsFailure(lastWindowsError(), path)
    }
    info.ReparseTag and NAME_SURROGATE != 0u
}

// The tag bit IsReparseTagNameSurrogate tests.
private const val NAME_SURROGATE = 0x2000_0000u

/** What `GetFileType` says [handle] is when it is a character device or a pipe; null for a disk file or no answer. */
@OptIn(ExperimentalForeignApi::class)
internal fun streamTypeOf(handle: HANDLE): FileType? = when (GetFileType(handle)) {
    FILE_TYPE_CHAR.convert<UInt>() -> FileType.CharacterDevice
    FILE_TYPE_PIPE.convert<UInt>() -> FileType.Fifo
    else -> null
}

/** The info of a device or pipe [type] whose details Windows does not give: size 0, [NO_TIME] and links null. */
private fun streamInfo(type: FileType): FileInfo = FileInfo(
    type = type,
    size = 0,
    modifiedAt = NO_TIME,
    changedAt = null,
    permissions = null,
    ownedByMe = null,
    links = null,
)

@OptIn(ExperimentalForeignApi::class)
private fun FILETIME.toInstant(): Instant = ticksToInstant(dwHighDateTime.toLong() shl 32 or dwLowDateTime.toLong())

/** The instant [fileTime], counted in FILETIME's ticks since 1601, names. */
private fun ticksToInstant(fileTime: Long): Instant {
    val ticks = fileTime - TICKS_TO_UNIX_EPOCH
    return Instant.fromEpochSeconds(ticks.floorDiv(TICKS_PER_SECOND), ticks.mod(TICKS_PER_SECOND) * NANOS_PER_TICK)
}

// Unverified on Windows.
@OptIn(ExperimentalForeignApi::class)
@InternalKernApi
public actual fun setLastModified(
    path: Path,
    time: Instant,
) {
    // SetFileTime reads zero as leave the time alone and all ones as stop updating it, so neither may be asked for.
    val seconds = time.epochSeconds + TICKS_TO_UNIX_EPOCH / TICKS_PER_SECOND
    val zero = seconds == 0L && time.nanosecondsOfSecond < NANOS_PER_TICK
    if (zero || seconds !in 0..<Long.MAX_VALUE / TICKS_PER_SECOND) {
        throw OsCallFailure(SystemCause.Other, path, "Windows keeps no modification time of $time")
    }
    val ticks = seconds * TICKS_PER_SECOND + time.nanosecondsOfSecond / NANOS_PER_TICK
    val handle = openHandle(path, FILE_WRITE_ATTRIBUTES.convert(), OPEN_EXISTING, FILE_FLAG_BACKUP_SEMANTICS.convert())
        ?: throw windowsFailure(lastWindowsError(), path)
    try {
        memScoped {
            val written = alloc<FILETIME>()
            written.dwLowDateTime = ticks.toUInt()
            written.dwHighDateTime = (ticks ushr 32).toUInt()
            if (SetFileTime(handle, null, null, written.ptr) == 0) throw windowsFailure(lastWindowsError(), path)
        }
    } finally {
        CloseHandle(handle)
    }
}
