package com.fromwau.kern.fs

import android.os.ParcelFileDescriptor
import android.system.Os
import com.fromwau.kern.ffm.OpenFlag
import com.fromwau.kern.host.Errno
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.host.valueHere
import com.fromwau.kern.path.Path
import java.io.FileDescriptor
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption

internal actual fun openFolder(
    path: Path,
    followLast: Boolean,
    toList: Boolean,
): OpenFolder? {
    if (!procFoldersHere) return null
    val text = path.toStringOrNull() ?: return openByNio(path, followLast)
    val flags = if (toList) FOLDER_OPEN else PIN_OPEN
    val following = if (followLast) flags and OpenFlag.NOFOLLOW.bit.inv() else flags
    return HeldProcFolder(numbered(osCall(path) { Os.open(text, following, 0) }), path)
}

/**
 * The folder at [path], a name that is not text, which [Os.open] does not take. java.nio opens it but tells no
 * descriptor, so the one it opened is found by the folder it leads to, and copied.
 */
private fun openByNio(
    path: Path,
    followLast: Boolean,
): OpenFolder = nioCall(path, followLast) {
    val nio = path.toNio()
    val found = nioStatus(nio, followLast)
    if (found.info.type != FileType.Directory) {
        throw OsCallFailure(SystemCause.NotFound, path, "Not a directory", Errno.ENOTDIR.valueHere())
    }
    FileChannel.open(nio, setOf(StandardOpenOption.READ) + linkOptions(followLast)).use {
        fileCalls.list(Path("/proc/self/fd")).firstNotNullOfOrNull { heldAs(it, found.key, path) }
    } ?: throw FolderMoved(path)
}

/** The folder open as the descriptor [link] names, held as [path], or null when that is not the one [key] tells. */
private fun heldAs(
    link: Path,
    key: FileKey,
    path: Path,
): OpenFolder? {
    // Another thread may close the descriptor or reuse its number meanwhile, so the copy is asked what it holds.
    val number = link.nameOrEmpty().toString().toInt()
    val copy = try {
        ParcelFileDescriptor.fromFd(number)
    } catch (_: IOException) {
        return null
    }
    val folder = HeldProcFolder(copy, path)
    val held = try {
        folder.status().key
    } catch (_: OsCallFailure) {
        // SELinux refuses the status of some descriptors the process was started with.
        null
    }
    if (held == key) return folder
    folder.close()
    return null
}

/** A copy of [fd], which it closes, that tells its number, or throws why none could be made. */
private fun numbered(fd: FileDescriptor): ParcelFileDescriptor {
    // The only public way to the descriptor's number below API 30. The copy keeps close-on-exec only from API 29;
    // Android's own process start closes every descriptor above 2 in the child, a native fork and exec would not.
    return try {
        ParcelFileDescriptor.dup(fd)
    } finally {
        closeQuietly(fd)
    }
}

/** A [ProcFolder] open as [held], since Android's [Os] has no fstatat; [path] names it in a failure. */
private class HeldProcFolder(
    private val held: ParcelFileDescriptor,
    private val path: Path,
) : ProcFolder(held.fd) {
    override fun status(): EntryStatus {
        val stat = osCall(path) { Os.fstat(held.fileDescriptor) }
        return EntryStatus(stat.toFileInfo(), stat.fileKey())
    }

    override fun ownStatusAt(path: Path): EntryStatus = byOsOrNio(
        path,
        followLast = false,
        os = { text -> osCall(path) { Os.lstat(text) }.let { EntryStatus(it.toFileInfo(), it.fileKey()) } },
        nio = { nioStatus(it, followLinks = false) },
    )

    override fun close() {
        try {
            held.close()
        } catch (_: IOException) {
        }
    }
}
