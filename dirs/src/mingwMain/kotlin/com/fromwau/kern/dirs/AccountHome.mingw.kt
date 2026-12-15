package com.fromwau.kern.dirs

import com.fromwau.kern.dirs.win32.kern_dirs_GetUserProfileDirectoryW
import com.fromwau.kern.dirs.win32.kern_dirs_lastError
import com.fromwau.kern.path.Path
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UShortVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.toKStringFromUtf16
import kotlinx.cinterop.value
import platform.windows.DWORDVar
import platform.windows.ERROR_INSUFFICIENT_BUFFER

/** This user's profile folder, as `GetUserProfileDirectoryW` names it, when it is an absolute path. */
@OptIn(ExperimentalForeignApi::class)
internal actual fun platformAccountHome(): Path? = memScoped {
    val size = alloc<DWORDVar>()
    size.value = 0u
    // With no buffer the call fails and sets size to the length it needs, the terminating NUL counted.
    if (kern_dirs_GetUserProfileDirectoryW(null, size.ptr) != 0) return@memScoped null
    if (kern_dirs_lastError() != ERROR_INSUFFICIENT_BUFFER.toUInt()) return@memScoped null
    val folder = allocArray<UShortVar>(size.value.toInt())
    if (kern_dirs_GetUserProfileDirectoryW(folder, size.ptr) == 0) return@memScoped null
    Path(folder.toKStringFromUtf16()).asRoot()
}
