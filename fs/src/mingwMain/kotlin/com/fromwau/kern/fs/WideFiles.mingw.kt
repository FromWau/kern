@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.entry
import com.fromwau.kern.text.InternalKernApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.toKStringFromUtf16
import kotlinx.io.RawSource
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
 * such as `\\.\COM3` keeps its own prefix, and a path already behind `\\?\` goes unit for unit, `/` included.
 */
internal fun Path.windowsName(): String {
    val written = windowsSpelling()
    // GetFullPathNameW would trim a trailing dot or space even behind the prefix, which is there to keep them.
    if (isVerbatim()) return written
    return fullPathOrNull(written)?.let(::verbatimOf) ?: written
}

/** This path as fs's own wide calls take it, for a kern module that makes such a call itself. */
@InternalKernApi
public fun Path.systemName(): String = windowsName()

/** What `GetFullPathNameW` makes of [text], or null when it fails or the result does not fit. */
internal fun fullPathOrNull(text: String): String? = memScoped {
    val buffer = allocArray<WCHARVar>(LONGEST_PATH)
    val length = GetFullPathNameW(text, LONGEST_PATH.convert(), buffer, null)
    if (length == 0u || length >= LONGEST_PATH.convert<UInt>()) null else buffer.toKStringFromUtf16()
}

/** fs's calls by path, made through the wide Windows APIs. */
internal object WideFileCalls : FileCalls {
    override fun source(path: Path): RawSource = openFileSource(path)

    override fun list(folder: Path): Collection<Path> = memScoped {
        val found = alloc<WIN32_FIND_DATAW>()
        val search = FindFirstFileW(folder.windowsName().trimEnd('\\') + "\\*", found.ptr)
        if (search == null || search == INVALID_HANDLE_VALUE) throw windowsFailure(lastWindowsError(), folder)
        try {
            buildList {
                do {
                    val name = OsString(found.cFileName.toKStringFromUtf16())
                    if (!name.isDotName()) add(folder.entry(name))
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
        // DeleteFileW refuses a name ending in a separator as invalid, which would hide why a folder there stays.
        val failure = deleteLink(path.withoutTrailingSeparator()) ?: return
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
