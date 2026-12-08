@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import kotlinx.io.files.Path
import platform.windows.BY_HANDLE_FILE_INFORMATION
import platform.windows.DWORDVar
import platform.windows.FILE_ATTRIBUTE_NORMAL
import platform.windows.FILE_FLAG_BACKUP_SEMANTICS
import platform.windows.FILE_FLAG_OPEN_REPARSE_POINT
import platform.windows.FILE_SHARE_DELETE
import platform.windows.FILE_SHARE_READ
import platform.windows.FILE_SHARE_WRITE
import platform.windows.FILE_STANDARD_INFO
import platform.windows.HANDLE
import platform.windows.INVALID_HANDLE_VALUE
import platform.windows._FILE_INFO_BY_HANDLE_CLASS.FileStandardInfo
import com.fromwau.kern.fs.win32.kern_fs_CreateFileW as CreateFileW
import com.fromwau.kern.fs.win32.kern_fs_GetFileId as GetFileId
import com.fromwau.kern.fs.win32.kern_fs_GetFileInformationByHandle as GetFileInformationByHandle
import com.fromwau.kern.fs.win32.kern_fs_GetFileInformationByHandleEx as GetFileInformationByHandleEx
import com.fromwau.kern.fs.win32.kern_fs_WriteFile as WriteFile
import com.fromwau.kern.fs.win32.kern_fs_file_id

// Shared every way, so a handle kern holds never blocks a writer, a reader, a rename or a delete.
internal const val SHARE_ALL = FILE_SHARE_READ or FILE_SHARE_WRITE or FILE_SHARE_DELETE

// Opens the entry at a path itself, a link not followed, and a folder as well as a file.
internal const val ENTRY_ITSELF = FILE_FLAG_OPEN_REPARSE_POINT or FILE_FLAG_BACKUP_SEMANTICS

/**
 * Opens [path] with [access], as [disposition] says, with [flags], shared every way; null when Windows refuses, with
 * the reason in [lastWindowsError].
 */
internal fun openHandle(
    path: Path,
    access: UInt,
    disposition: Int,
    flags: UInt = FILE_ATTRIBUTE_NORMAL.convert(),
): HANDLE? {
    val handle = CreateFileW(path.windowsName(), access, SHARE_ALL.convert(), null, disposition.convert(), flags, null)
    return handle.takeUnless { it == null || it == INVALID_HANDLE_VALUE }
}

/**
 * Whether the file this handle is open on is deleted, pending until its last handle closes or already without a name;
 * null when Windows refuses to say, with the reason in [lastWindowsError].
 */
internal fun HANDLE.deleted(): Boolean? = memScoped {
    val info = alloc<FILE_STANDARD_INFO>()
    if (!readStandardInfo(info)) return null
    info.DeletePending.toInt() != 0 || info.NumberOfLinks == 0u
}

/** Fills [info] for the file this handle is open on; false when Windows refuses, the reason in [lastWindowsError]. */
internal fun HANDLE.readStandardInfo(info: FILE_STANDARD_INFO): Boolean =
    GetFileInformationByHandleEx(this, FileStandardInfo, info.ptr, sizeOf<FILE_STANDARD_INFO>().convert()) != 0

/** What tells one file from another on Windows: the volume it is on and its index there, its device and inode. */
internal data class FileKey(
    val volume: ULong,
    val idHigh: ULong,
    val idLow: ULong,
)

/**
 * The [FileKey] of the file open here, or null when Windows refuses, with the reason in [lastWindowsError]. A file
 * system without a 128-bit id, such as FAT, gives its 64-bit index, which on NTFS is the same id's low half.
 */
internal fun HANDLE.fileKey(): FileKey? = memScoped {
    val id = alloc<kern_fs_file_id>()
    if (GetFileId(this@fileKey, id.ptr) != 0) return@memScoped FileKey(id.volume, id.idHigh, id.idLow)
    val info = alloc<BY_HANDLE_FILE_INFORMATION>()
    if (GetFileInformationByHandle(this@fileKey, info.ptr) == 0) return@memScoped null
    val index = info.nFileIndexHigh.toULong() shl 32 or info.nFileIndexLow.toULong()
    FileKey(info.dwVolumeSerialNumber.toULong(), idHigh = 0u, idLow = index)
}

/** Writes all of [bytes] through [handle], open on [path], answering why it could not. */
internal fun writeFully(
    handle: HANDLE,
    bytes: ByteArray,
    path: Path,
): Exception? = writeCounted(handle, bytes, path)?.failure

/** Writes all of [bytes] through [handle], open on [path], answering how many went in before it could not, and why. */
internal fun writeCounted(
    handle: HANDLE,
    bytes: ByteArray,
    path: Path,
): Unwritten? {
    if (bytes.isEmpty()) return null
    return memScoped {
        val written = alloc<DWORDVar>()
        bytes.usePinned { pinned ->
            var offset = 0
            while (offset < bytes.size) {
                val left = bytes.size - offset
                if (WriteFile(handle, pinned.addressOf(offset), left.convert(), written.ptr, null) == 0) {
                    return@memScoped Unwritten(offset.toLong(), windowsFailure(lastWindowsError(), path))
                }
                // Asked again, it would take nothing again, forever.
                if (written.value == 0u) {
                    val failure = OsCallFailure(SystemCause.WriteZero, path, "wrote none of the $left bytes left")
                    return@memScoped Unwritten(offset.toLong(), failure)
                }
                offset += written.value.toInt()
            }
        }
        null
    }
}
