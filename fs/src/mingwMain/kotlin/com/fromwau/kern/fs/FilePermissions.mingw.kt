@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.fs

import com.fromwau.kern.path.Path
import com.fromwau.kern.text.InternalKernApi
import kotlinx.cinterop.ExperimentalForeignApi
import platform.windows.INVALID_FILE_ATTRIBUTES
import com.fromwau.kern.fs.win32.kern_fs_GetFileAttributesW as GetFileAttributesW
import com.fromwau.kern.fs.win32.kern_fs_SetFileAttributesW as SetFileAttributesW

internal actual fun permissionBits(path: Path): Int? =
    modeOfWindowsAttributes(attributesOf(path), path.nameOrEmpty().toString())

@InternalKernApi
public actual fun setFilePermissions(
    path: Path,
    bits: Int,
) {
    val attributes = attributesOf(path)
    val wanted = windowsAttributesFor(attributes, bits)
    if (wanted != attributes && SetFileAttributesW(path.windowsName(), wanted) == 0) {
        throw windowsFailure(lastWindowsError(), path)
    }
}

private fun attributesOf(path: Path): UInt {
    val attributes = GetFileAttributesW(path.windowsName())
    if (attributes == INVALID_FILE_ATTRIBUTES) throw windowsFailure(lastWindowsError(), path)
    return attributes
}

// A Windows file has no group to keep.
internal actual fun copyGroup(
    from: Path,
    to: Path,
): Boolean = true

// A Windows folder takes its access rules from the folder it is made in.
internal actual fun restrictToOwner(path: Path) = Unit

// Windows has no execute bit: what runs is decided by the file's extension.
internal actual fun mayExecuteAt(path: Path): Boolean = true
