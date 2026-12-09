@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.fs

import com.fromwau.kern.text.InternalKernApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.io.files.Path
import platform.windows.FILE_ATTRIBUTE_DIRECTORY
import platform.windows.FILE_ATTRIBUTE_READONLY
import platform.windows.INVALID_FILE_ATTRIBUTES
import com.fromwau.kern.fs.win32.kern_fs_GetFileAttributesW as GetFileAttributesW
import com.fromwau.kern.fs.win32.kern_fs_SetFileAttributesW as SetFileAttributesW

// As the C runtime's stat reads them: readable by all, writable unless read-only, and executable for a folder or a
// name Windows runs.
internal actual fun permissionBits(path: Path): Int? {
    val attributes = attributesOf(path)
    var bits = WindowsMode.AllRead.bits
    if (attributes and FILE_ATTRIBUTE_READONLY.toUInt() == 0u) bits = bits or WindowsMode.AllWrite.bits
    val runs = path.name.substringAfterLast('.', "").lowercase() in PROGRAM_EXTENSIONS
    if (attributes and FILE_ATTRIBUTE_DIRECTORY.toUInt() != 0u || runs) bits = bits or WindowsMode.AllExecute.bits
    return bits
}

// As the C runtime's chmod: only the owner's write bit counts, and it decides whether the file is read-only.
@InternalKernApi
public actual fun setFilePermissions(
    path: Path,
    bits: Int,
) {
    val attributes = attributesOf(path)
    val readOnly = FILE_ATTRIBUTE_READONLY.toUInt()
    val writable = bits and WindowsMode.OwnerWrite.bits != 0
    val wanted = if (writable) attributes and readOnly.inv() else attributes or readOnly
    if (wanted != attributes && SetFileAttributesW(path.windowsName(), wanted) == 0) {
        throw windowsFailure(lastWindowsError(), path)
    }
}

private fun attributesOf(path: Path): UInt {
    val attributes = GetFileAttributesW(path.windowsName())
    if (attributes == INVALID_FILE_ATTRIBUTES) throw windowsFailure(lastWindowsError(), path)
    return attributes
}

/** The mode bits the C runtime reads a Windows file's read-only flag and kind as. */
private enum class WindowsMode(val bits: Int) {
    AllRead(0b100_100_100),
    AllWrite(0b010_010_010),
    AllExecute(0b001_001_001),
    OwnerWrite(0b010_000_000),
}

private val PROGRAM_EXTENSIONS = setOf("exe", "bat", "cmd", "com")

// A Windows file has no group to keep.
internal actual fun copyGroup(
    from: Path,
    to: Path,
): Boolean = true

// A Windows folder takes its access rules from the folder it is made in.
internal actual fun restrictToOwner(path: Path) = Unit

// Windows has no execute bit: what runs is decided by the file's extension.
internal actual fun mayExecuteAt(path: Path): Boolean = true
