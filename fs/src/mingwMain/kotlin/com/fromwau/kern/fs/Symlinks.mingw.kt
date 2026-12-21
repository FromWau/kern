package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.text.InternalKernApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.toKStringFromUtf16
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import platform.windows.DELETE
import platform.windows.DWORDVar
import platform.windows.ERROR_ACCESS_DENIED
import platform.windows.ERROR_DIRECTORY
import platform.windows.ERROR_DIR_NOT_EMPTY
import platform.windows.ERROR_INVALID_FUNCTION
import platform.windows.FILE_ATTRIBUTE_DIRECTORY
import platform.windows.FILE_ATTRIBUTE_REPARSE_POINT
import platform.windows.FSCTL_GET_REPARSE_POINT
import platform.windows.FSCTL_SET_REPARSE_POINT
import platform.windows.GENERIC_WRITE
import platform.windows.GetLogicalDrives
import platform.windows.HANDLE
import platform.windows.INVALID_FILE_ATTRIBUTES
import platform.windows.MAXIMUM_REPARSE_DATA_BUFFER_SIZE
import platform.windows.MAX_PATH
import platform.windows.MOVEFILE_REPLACE_EXISTING
import platform.windows.OPEN_EXISTING
import platform.windows.QueryDosDeviceW
import platform.windows.SYMBOLIC_LINK_FLAG_ALLOW_UNPRIVILEGED_CREATE
import platform.windows.SYMBOLIC_LINK_FLAG_DIRECTORY
import platform.windows.SYNCHRONIZE
import platform.windows.VOLUME_NAME_DOS
import platform.windows.VOLUME_NAME_NT
import platform.windows.WCHARVar
import com.fromwau.kern.fs.win32.kern_fs_CloseHandle as CloseHandle
import com.fromwau.kern.fs.win32.kern_fs_CreateDirectoryW as CreateDirectoryW
import com.fromwau.kern.fs.win32.kern_fs_CreateHardLinkW as CreateHardLinkW
import com.fromwau.kern.fs.win32.kern_fs_CreateSymbolicLinkW as CreateSymbolicLinkW
import com.fromwau.kern.fs.win32.kern_fs_DeleteFileW as DeleteFileW
import com.fromwau.kern.fs.win32.kern_fs_DeletePosix as DeletePosix
import com.fromwau.kern.fs.win32.kern_fs_DeviceIoControl as DeviceIoControl
import com.fromwau.kern.fs.win32.kern_fs_GetFileAttributesW as GetFileAttributesW
import com.fromwau.kern.fs.win32.kern_fs_GetFinalPathNameByHandleW as GetFinalPathNameByHandleW
import com.fromwau.kern.fs.win32.kern_fs_MoveFileExW as MoveFileExW
import com.fromwau.kern.fs.win32.kern_fs_RemoveDirectoryW as RemoveDirectoryW
import com.fromwau.kern.fs.win32.kern_fs_RenamePosix as RenamePosix

// Unverified on Windows. The link's own reparse data is read rather than where it leads, and a relative target stays
// relative. A write follows a dangling link through this; one whose target exists it writes through in place.
internal actual fun readLinkTarget(path: Path): OsString =
    OsString(userSpelling(linkTextOf(reparseDataOf(path), path), ::fullPathOrNull))

/** The target the link's reparse [data], read at [path], holds, as [linkTargetOf] reads it. */
private fun linkTextOf(
    data: ByteArray,
    path: Path,
): String =
    linkTargetOf(data, data.size) ?: throw OsCallFailure(SystemCause.Other, path, "reparse data names no link target")

/** The REPARSE_DATA_BUFFER of the reparse point at [path] itself. */
@OptIn(ExperimentalForeignApi::class)
internal fun reparseDataOf(path: Path): ByteArray {
    val handle = openHandle(path, 0u, OPEN_EXISTING, ENTRY_ITSELF.convert())
        ?: throw windowsFailure(lastWindowsError(), path)
    try {
        val data = ByteArray(MAXIMUM_REPARSE_DATA_BUFFER_SIZE)
        val filled = memScoped {
            val returned = alloc<DWORDVar>()
            val done = data.usePinned { pinned ->
                DeviceIoControl(
                    handle,
                    FSCTL_GET_REPARSE_POINT.convert(),
                    null,
                    0u,
                    pinned.addressOf(0),
                    data.size.convert(),
                    returned.ptr,
                    null,
                )
            }
            if (done == 0) throw windowsFailure(lastWindowsError(), path)
            returned.value.toInt()
        }
        return data.copyOf(filled)
    } finally {
        CloseHandle(handle)
    }
}

/** Gives [path], a file or folder, the reparse point [data], a REPARSE_DATA_BUFFER; null once done, else why not. */
@OptIn(ExperimentalForeignApi::class)
internal fun setReparseData(
    path: Path,
    data: ByteArray,
): Exception? {
    val handle = openHandle(path, GENERIC_WRITE.convert(), OPEN_EXISTING, ENTRY_ITSELF.convert())
        ?: return windowsFailure(lastWindowsError(), path)
    try {
        val done = memScoped {
            val returned = alloc<DWORDVar>()
            data.usePinned { pinned ->
                DeviceIoControl(
                    handle,
                    FSCTL_SET_REPARSE_POINT.convert(),
                    pinned.addressOf(0),
                    data.size.convert(),
                    null,
                    0u,
                    returned.ptr,
                    null,
                )
            }
        }
        return if (done != 0) null else windowsFailure(lastWindowsError(), path)
    } finally {
        CloseHandle(handle)
    }
}

// A link to a folder is removed as a folder, which DeleteFileW refuses as access denied.
@OptIn(ExperimentalForeignApi::class)
internal actual fun deleteLink(path: Path): Exception? {
    if (deletedAtOnce(path)) return null
    val name = path.windowsName()
    if (DeleteFileW(name) != 0) return null
    val fileError = lastWindowsError()
    if (fileError != ERROR_ACCESS_DENIED.convert<UInt>()) return windowsFailure(fileError, path)
    if (RemoveDirectoryW(name) != 0) return null
    val folderError = lastWindowsError()
    // Not a folder after all, so the file removal's refusal is the one that explains it.
    val code = if (folderError == ERROR_DIRECTORY.convert<UInt>()) fileError else folderError
    return windowsFailure(code, path)
}

// False where the file system refuses a POSIX delete, as FAT does; DeleteFileW then removes it or says why.
@OptIn(ExperimentalForeignApi::class)
private fun deletedAtOnce(path: Path): Boolean {
    val handle = openHandle(path, DELETE.convert(), OPEN_EXISTING, ENTRY_ITSELF.convert()) ?: return false
    try {
        return DeletePosix(handle) != 0
    } finally {
        CloseHandle(handle)
    }
}

// Unverified on Windows, as is whether it replaces a link at the target as a link.
internal actual fun moveLink(
    path: Path,
    target: Path,
): Exception? = moveReplacing(path, target)

/**
 * Renames [path] to [target], replacing what is there as a rename does on Linux, or answers why it could not. Windows
 * replaces a link to a folder in one step only with POSIX semantics, and only by a folder or a link to one, so where
 * it refuses, such a link, when a symlink or a junction, is removed first, leaving nothing at [target] for that
 * moment, and made again, a junction as a junction, when the rename still fails; [LinkNotPutBack] when it cannot be.
 * [rename] answers as [renameReplacing].
 */
@OptIn(ExperimentalForeignApi::class)
internal fun moveReplacing(
    path: Path,
    target: Path,
    rename: (from: Path, to: Path) -> UInt? = ::renameReplacing,
): Exception? {
    val refused = rename(path, target) ?: return null
    if (refused != ERROR_ACCESS_DENIED.convert<UInt>() || !isFolderLink(target)) return windowsFailure(refused, path)
    val old = try {
        reparseDataOf(target)
    } catch (e: Exception) {
        return e
    }
    // Only a symlink or a junction can be made again, so any other link is never removed and the refusal stands.
    if (linkTargetOf(old, old.size) == null) return windowsFailure(refused, path)
    if (RemoveDirectoryW(target.windowsName()) == 0) return windowsFailure(lastWindowsError(), target)
    val failure = windowsFailure(rename(path, target) ?: return null, path)
    val notPutBack = putFolderLinkBack(target, old) ?: return failure
    notPutBack.addSuppressed(failure)
    return LinkNotPutBack(notPutBack)
}

/**
 * Makes [path] again the link to a folder its reparse [data] held: a junction from that data itself, which needs no
 * privilege, and a symlink as [createLink] makes one. Null once made, else why not, with nothing left at [path].
 */
@OptIn(ExperimentalForeignApi::class)
private fun putFolderLinkBack(
    path: Path,
    data: ByteArray,
): Exception? {
    if (!isJunctionData(data)) return makeSymlink(path, linkTextOf(data, path), folder = true)
    if (CreateDirectoryW(path.windowsName(), null) == 0) return windowsFailure(lastWindowsError(), path)
    val failure = setReparseData(path, data) ?: return null
    // An empty folder in the link's place would read as a folder that was never there.
    val _ = RemoveDirectoryW(path.windowsName())
    return failure
}

/**
 * Renames [path] over [target] as `MoveFileExW` does and, where that is refused, with POSIX semantics, which on NTFS
 * also replace a file another handle holds open with delete sharing, and an empty folder by a folder. Null once
 * renamed, otherwise the error code of the first refusal, or `ERROR_DIR_NOT_EMPTY` when the POSIX rename says the
 * folder at [target] holds entries, as Rust's rename answers.
 */
@OptIn(ExperimentalForeignApi::class)
private fun renameReplacing(
    path: Path,
    target: Path,
): UInt? {
    if (MoveFileExW(path.windowsName(), target.windowsName(), MOVEFILE_REPLACE_EXISTING.convert()) != 0) return null
    val refused = lastWindowsError()
    // Not every file system takes a POSIX rename, so it is the fallback and not the first try.
    if (refused != ERROR_ACCESS_DENIED.convert<UInt>()) return refused
    val posixRefused = posixRenameRefusal(path, target) ?: return null
    return if (posixRefused == ERROR_DIR_NOT_EMPTY.convert<UInt>()) posixRefused else refused
}

/**
 * Renames [path] itself, a link not followed, over [target] with POSIX semantics; null once renamed, otherwise the
 * error code Windows refused it with.
 */
@OptIn(ExperimentalForeignApi::class)
private fun posixRenameRefusal(
    path: Path,
    target: Path,
): UInt? {
    val access = (DELETE or SYNCHRONIZE).convert<UInt>()
    val handle = openHandle(path, access, OPEN_EXISTING, ENTRY_ITSELF.convert()) ?: return lastWindowsError()
    try {
        return if (RenamePosix(handle, target.windowsName()) != 0) null else lastWindowsError()
    } finally {
        CloseHandle(handle)
    }
}

/** Whether [path] itself is a link to a folder, which Windows keeps as a folder entry. */
@OptIn(ExperimentalForeignApi::class)
internal fun isFolderLink(path: Path): Boolean {
    val attributes = GetFileAttributesW(path.windowsName())
    val folderLink = (FILE_ATTRIBUTE_REPARSE_POINT or FILE_ATTRIBUTE_DIRECTORY).convert<UInt>()
    if (attributes == INVALID_FILE_ATTRIBUTES || attributes and folderLink != folderLink) return false
    return try {
        isNameSurrogateAt(path)
    } catch (_: Exception) {
        false
    }
}

// Unverified on Windows. A link to a folder has to say so when it is made, so the target is looked up from the link's
// folder; one that does not exist yet is made as a link to a file.
@OptIn(ExperimentalForeignApi::class)
internal actual fun createLink(
    path: Path,
    target: Path,
): Exception? {
    val attributes = GetFileAttributesW(linkedPath(path, target).windowsName())
    val isFolder = attributes != INVALID_FILE_ATTRIBUTES && (attributes and FILE_ATTRIBUTE_DIRECTORY.toUInt()) != 0u
    // The target is stored as written, and one spelled with `/` would not split there as a link's target.
    return makeSymlink(path, target.windowsSpelling(), isFolder)
}

@InternalKernApi
@OptIn(ExperimentalForeignApi::class)
public actual fun createHardLink(
    path: Path,
    target: Path,
): Exception? =
    if (CreateHardLinkW(path.windowsName(), target.windowsName(), null) != 0) {
        null
    } else {
        windowsFailure(lastWindowsError(), path)
    }

/** Makes [path] a symlink storing [stored], one to a [folder] or to a file; null once made, else why not. */
@OptIn(ExperimentalForeignApi::class)
private fun makeSymlink(
    path: Path,
    stored: String,
    folder: Boolean,
): Exception? {
    // Lets Developer Mode make links without elevation.
    val unprivileged = SYMBOLIC_LINK_FLAG_ALLOW_UNPRIVILEGED_CREATE.convert<UInt>()
    val flags = unprivileged or if (folder) SYMBOLIC_LINK_FLAG_DIRECTORY.convert<UInt>() else 0u
    if (CreateSymbolicLinkW(path.windowsName(), stored, flags).toInt() != 0) return null
    return windowsFailure(lastWindowsError(), path)
}

// GetFullPathNameW does not follow links, so the handle is asked for its final path instead.
@OptIn(ExperimentalForeignApi::class)
internal actual fun realPath(path: Path): Path {
    val handle = openExisting(path, access = 0u) ?: throw windowsFailure(lastWindowsError(), path)
    try {
        val final = finalPathOf(handle, VOLUME_NAME_DOS.convert()) ?: run {
            val error = lastWindowsError()
            // A drive made without the Mount Manager, as by some RAM disk drivers, has no DOS name for Windows to
            // give, so its letter is looked up from its NT path, as Rust's canonicalize does.
            val onOwnDrive = if (error == ERROR_INVALID_FUNCTION.convert<UInt>()) {
                finalPathOf(handle, VOLUME_NAME_NT.convert())?.let { verbatimDrivePathOf(it, dosDevices()) }
            } else {
                null
            }
            onOwnDrive ?: throw windowsFailure(error, path)
        }
        return Path(userSpelling(final, ::fullPathOrNull))
    } finally {
        CloseHandle(handle)
    }
}

/** The final path of the file open as [handle], its volume spelled as [flags] ask; null when Windows refuses. */
@OptIn(ExperimentalForeignApi::class)
private fun finalPathOf(
    handle: HANDLE,
    flags: UInt,
): String? = memScoped {
    val buffer = allocArray<WCHARVar>(LONGEST_PATH)
    val length = GetFinalPathNameByHandleW(handle, buffer, LONGEST_PATH.convert(), flags)
    if (length == 0u || length >= LONGEST_PATH.convert<UInt>()) null else buffer.toKStringFromUtf16()
}

/** Each drive letter there is, with the NT device `QueryDosDeviceW` says it stands for. */
@OptIn(ExperimentalForeignApi::class)
private fun dosDevices(): Map<Char, String> = memScoped {
    val letters = GetLogicalDrives()
    val buffer = allocArray<WCHARVar>(MAX_PATH)
    buildMap {
        for (index in 0..<DRIVE_LETTERS) {
            if (letters and (1u shl index) == 0u) continue
            val letter = 'A' + index
            if (QueryDosDeviceW("$letter:", buffer, MAX_PATH.convert()) != 0u) put(letter, buffer.toKStringFromUtf16())
        }
    }
}

// GetLogicalDrives' bits, A to Z.
private const val DRIVE_LETTERS = 26

internal actual val systemTakesDotDotByName: Boolean = true
