package com.fromwau.kern.fs

import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.text.InternalKernApi

internal actual fun isSymlink(path: Path): Boolean = try {
    ownFileTypeAt(path) == FileType.Symlink
} catch (_: Exception) {
    false
}

internal actual fun readLinkTarget(path: Path): OsString = FfmFiles.calls().posix.linkTargetAt(path)

internal actual fun deleteLink(path: Path): Exception? = failureOf { unlink(path) }

internal actual fun moveLink(
    path: Path,
    target: Path,
): Exception? = failureOf { rename(path, target) }

internal actual fun createLink(
    path: Path,
    target: Path,
): Exception? = failureOf { symlink(path, target) }

@InternalKernApi
public actual fun createHardLink(
    path: Path,
    target: Path,
): Exception? = failureOf { failureOrNull(hardLink(path, target), about = path) }

internal actual fun realPath(path: Path): Path {
    val calls = FfmFiles.calls().posix
    return calls.realPathOf(path).orThrow(calls, about = path)
}

/** Why [call] on the C library's calls failed, or why there are none here, or null. */
internal inline fun failureOf(call: FfmPosixCalls.() -> OsCallFailure?): Exception? {
    val calls = try {
        FfmFiles.calls().posix
    } catch (e: NativeUnavailableFailure) {
        return e
    }
    return calls.call()
}
