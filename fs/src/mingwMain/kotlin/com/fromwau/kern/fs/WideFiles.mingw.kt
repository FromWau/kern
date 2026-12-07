@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.MemScope
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.toKStringFromUtf16
import kotlinx.io.files.Path
import platform.windows.ERROR_NO_MORE_FILES
import platform.windows.FindClose
import platform.windows.GetFullPathNameW
import platform.windows.INVALID_HANDLE_VALUE
import platform.windows.WCHARVar
import platform.windows.WIN32_FIND_DATAW
import com.fromwau.kern.fs.win32.kern_fs_FindFirstFileW as FindFirstFileW
import com.fromwau.kern.fs.win32.kern_fs_FindNextFileW as FindNextFileW

/**
 * This path as the wide Windows calls take it: absolute, with `\` between names, and behind the `\\?\` prefix that
 * lifts the 260-character limit, or as written for the call to refuse when Windows cannot make it absolute. A device
 * such as `\\.\COM3` keeps its own prefix.
 */
internal fun Path.windowsName(): String {
    val written = toString()
    // GetFullPathNameW would trim a trailing dot or space even behind the prefix, which is there to keep them.
    if (written.startsWith(VERBATIM_PREFIX)) return written.replace('/', '\\')
    return memScoped { prefixed(written) }
}

private fun MemScope.prefixed(written: String): String {
    val buffer = allocArray<WCHARVar>(LONGEST_PATH)
    val length = GetFullPathNameW(written, LONGEST_PATH.convert(), buffer, null)
    if (length == 0u || length >= LONGEST_PATH.convert<UInt>()) return written
    val full = buffer.toKStringFromUtf16()
    return when {
        full.startsWith(VERBATIM_PREFIX) || full.startsWith("\\\\.\\") -> full
        full.startsWith("\\\\") -> VERBATIM_UNC_PREFIX + full.removePrefix("\\\\")
        else -> VERBATIM_PREFIX + full
    }
}

/** The calls kotlinx-io makes through the ANSI APIs here, made through the wide ones. */
internal object WideFileCalls : FileCalls {
    override fun list(folder: Path): Collection<Path> = memScoped {
        val found = alloc<WIN32_FIND_DATAW>()
        val search = FindFirstFileW(folder.windowsName() + "\\*", found.ptr)
        if (search == null || search == INVALID_HANDLE_VALUE) throw windowsFailure(lastWindowsError(), folder)
        try {
            buildList {
                do {
                    val name = found.cFileName.toKStringFromUtf16()
                    if (name != "." && name != "..") add(Path(folder, name))
                } while (FindNextFileW(search, found.ptr) != 0)
                val error = lastWindowsError()
                if (error != ERROR_NO_MORE_FILES.convert<UInt>()) throw windowsFailure(error, folder)
            }
        } finally {
            FindClose(search)
        }
    }

    override fun delete(
        path: Path,
        mustExist: Boolean,
    ) {
        val failure = deleteLink(path) ?: return
        if (!mustExist && failure.ioCause() == SystemCause.NotFound) return
        throw failure
    }

    override fun move(
        from: Path,
        to: Path,
    ) {
        moveReplacing(from, to)?.let { throw it }
    }
}

internal actual val fileCalls: FileCalls = WideFileCalls

/** The longest path the wide Windows calls take, in UTF-16 units. */
internal const val LONGEST_PATH = 32_768
