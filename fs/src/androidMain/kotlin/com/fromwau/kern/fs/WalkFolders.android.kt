package com.fromwau.kern.fs

import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import com.fromwau.kern.ffm.OpenFlag
import com.fromwau.kern.result.Result
import java.io.IOException
import kotlinx.io.files.Path

/**
 * Opens [real] as a folder with no link followed at its name, as the JVM does: a file, FIFO or link put there by now
 * fails the open instead of being opened.
 */
internal actual fun openWalkFolder(real: Path): WalkHold {
    // OsConstants has no O_DIRECTORY at any API level, so its Linux value comes from OpenFlag.
    val flags = OsConstants.O_RDONLY or OpenFlag.DIRECTORY.bit or OsConstants.O_NOFOLLOW or OpenFlag.CLOEXEC.bit
    val fd = try {
        Os.open(real.toString(), flags, 0)
    } catch (e: ErrnoException) {
        return if (e.errno in MOVED_ERRNOS) WalkHold.Moved else WalkHold.ByPath
    }
    // The only public way to the descriptor's number below API 30. The copy keeps close-on-exec only from API 29;
    // Android's own process start closes every descriptor above 2 in the child, a native fork and exec would not.
    val numbered = try {
        ParcelFileDescriptor.dup(fd)
    } catch (_: IOException) {
        null
    } finally {
        closeQuietly(fd)
    }
    return if (numbered == null) WalkHold.ByPath else WalkHold.Held(FdWalkFolder(numbered))
}

private val MOVED_ERRNOS = setOf(OsConstants.ENOENT, OsConstants.ELOOP, OsConstants.ENOTDIR)

/**
 * A [WalkFolder] open as [held], whose entries are looked up through its `/proc/self/fd` link, which the kernel
 * resolves to the open folder itself: Android's [Os] has no fstatat.
 */
private class FdWalkFolder(
    private val held: ParcelFileDescriptor,
) : WalkFolder {
    override fun ownInfo(entry: Path): Result<FileInfo, FileError.LookupError> = entry.ownInfoInHeld { name ->
        osCall(entry) { Os.lstat("/proc/self/fd/${held.fd}/$name") }.toFileInfo()
    }

    override fun close() {
        try {
            held.close()
        } catch (_: IOException) {
        }
    }
}
