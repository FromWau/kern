package com.fromwau.kern.fs

import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Result
import java.io.IOException

/**
 * Opens [real] as a folder with no link followed at its name, as the JVM does: a file, FIFO or link put there by now
 * fails the open instead of being opened.
 */
internal actual fun openWalkFolder(real: Path): WalkHold {
    // java.nio has no open that holds a folder, so a folder with no exact text is walked by path.
    val text = real.toStringOrNull() ?: return WalkHold.ByPath
    val fd = try {
        Os.open(text, FOLDER_OPEN, 0)
    } catch (e: ErrnoException) {
        return if (e.errno.meansFolderMoved()) WalkHold.Moved else WalkHold.ByPath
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

/**
 * A [WalkFolder] open as [held], whose entries are looked up through its `/proc/self/fd` link, which the kernel
 * resolves to the open folder itself: Android's [Os] has no fstatat.
 */
private class FdWalkFolder(
    private val held: ParcelFileDescriptor,
) : WalkFolder {
    override fun ownInfo(entry: Path): Result<FileInfo, FileError.LookupError> = entry.ownInfoInHeld { name ->
        byOsOrNio(
            Path("/proc/self/fd/${held.fd}") / name,
            followLast = false,
            os = { text -> osCall(entry) { Os.lstat(text) }.toFileInfo() },
            nio = { nioFileInfo(it, followLinks = false) },
        )
    }

    override fun close() {
        try {
            held.close()
        } catch (_: IOException) {
        }
    }
}
