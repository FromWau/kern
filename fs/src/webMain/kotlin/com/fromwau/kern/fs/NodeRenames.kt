package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.toNodeBuffer

/**
 * Renames [path] over [target], a link not followed, as Node's `renameSync` does; throws why it could not. On a
 * Windows host with `node:ffi` it then does what kern's mingw build does where Windows refuses: libuv renames with
 * `MoveFileExW` alone, which refuses a file another handle holds open and a link to a folder at [target]. A refused
 * rename is made again with POSIX semantics, and where that is refused too and [target] is a link, the link is moved
 * aside to a name [Leftover.StagedLink] stands for, leaving nothing at [target] for that moment, the rename is made
 * again, and the link is moved back where it still fails, or [LinkNotPutBack] where it cannot be. Without
 * `node:ffi` the first refusal stands.
 */
internal fun moveReplacing(
    path: Path,
    target: Path,
    posixRename: ((from: Path, to: Path) -> Int)? = windowsPosixRename(),
    rename: (from: Path, to: Path) -> Unit = ::nodeRename,
    isLink: (Path) -> Boolean = ::isSymlink,
) {
    val refused = try {
        return rename(path, target)
    } catch (e: OsCallFailure) {
        // libuv reports MoveFileExW's ERROR_ACCESS_DENIED as EPERM.
        if (posixRename == null || e.ioCause != SystemCause.Denied) throw e
        e
    }
    when (val code = posixRename(path, target)) {
        0 -> return
        // As Rust's rename answers a folder that holds entries.
        ERROR_DIR_NOT_EMPTY -> throw windowsFailure(code, path)
    }
    if (!isLink(target)) throw refused
    val aside = target.besideWith(STAGED_LINK_SUFFIX)
    try {
        rename(target, aside)
    } catch (_: OsCallFailure) {
        throw refused
    }
    try {
        rename(path, target)
    } catch (failure: OsCallFailure) {
        try {
            rename(aside, target)
        } catch (notPutBack: OsCallFailure) {
            notPutBack.addSuppressed(failure)
            throw LinkNotPutBack(notPutBack)
        }
        throw failure
    }
    // The rename is done; a link left aside is a leftover the next leftovers call finds.
    val _ = deleteLink(aside)
}

/** Node's own `renameSync` of [from] over [to]. */
internal fun nodeRename(
    from: Path,
    to: Path,
) = nodeCall(from) { nodeFs.renameSync(from.toNodeBuffer(), to.toNodeBuffer()) }

/** [WindowsCalls.renamePosix] on a Windows host with `node:ffi`, and null anywhere else. */
private fun windowsPosixRename(): ((from: Path, to: Path) -> Int)? {
    val windows = nodeWindowsHere() ?: return null
    return { from, to -> windows.renamePosix(windowsNameOf(from, windows), windowsNameOf(to, windows)) }
}
