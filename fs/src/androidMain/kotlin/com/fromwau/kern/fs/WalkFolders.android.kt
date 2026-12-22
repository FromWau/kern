package com.fromwau.kern.fs

import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import com.fromwau.kern.ffm.OpenFlag
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Result
import java.io.FileDescriptor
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
    return numbered(fd)?.let { WalkHold.Held(FdWalkFolder(it)) } ?: WalkHold.ByPath
}

internal actual fun openLookupFolder(path: Path): LookupFolder? {
    val text = path.toStringOrNull() ?: return null
    val held = numbered(osCall(path) { Os.open(text, FOLDER_OPEN or OpenFlag.PATH.bit, 0) }) ?: return null
    return PathLookupFolder(Path("/proc/self/fd/${held.fd}")) { closeQuietly(held) }
}

/** A copy of [fd], which it closes, that tells its number; null when no copy could be made. */
private fun numbered(fd: FileDescriptor): ParcelFileDescriptor? {
    // The only public way to the descriptor's number below API 30. The copy keeps close-on-exec only from API 29;
    // Android's own process start closes every descriptor above 2 in the child, a native fork and exec would not.
    return try {
        ParcelFileDescriptor.dup(fd)
    } catch (_: IOException) {
        null
    } finally {
        closeQuietly(fd)
    }
}

private fun closeQuietly(held: ParcelFileDescriptor) {
    try {
        held.close()
    } catch (_: IOException) {
    }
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

    override fun close() = closeQuietly(held)
}
