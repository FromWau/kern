package com.fromwau.kern.fs

import com.fromwau.kern.ffm.AT_FDCWD
import com.fromwau.kern.ffm.OpenFlag
import com.fromwau.kern.host.Errno
import kotlinx.io.files.Path

internal actual fun holdFolder(path: Path): HeldFolder {
    val calls = FfmFiles.here ?: return holdFolderByPath(path)
    return openHeld(calls, AT_FDCWD, path.toString(), path)
}

/** How a held folder is opened: never through a link at its name, and never handed to a child process. */
internal val FOLDER_OPEN: Int
    get() = OpenFlag.RDONLY.bit or OpenFlag.DIRECTORY.bit or OpenFlag.NOFOLLOW.bit or OpenFlag.CLOEXEC.bit

/** What an open of a folder answers once the name holds no folder, or a link: it was moved or replaced. */
internal val MOVED_ERRNOS: Set<Int> = setOf(Errno.ENOENT, Errno.ELOOP, Errno.ENOTDIR).map { it.linux }.toSet()

/** The folder [name] in the folder open as [folder], at [path], held open; [LevelMoved] when no folder is there. */
private fun openHeld(
    calls: FfmFiles,
    folder: Int,
    name: String,
    path: Path,
): HeldFolder = when (val opened = calls.openAt(folder, name, FOLDER_OPEN)) {
    is Opened.Fd -> FdHeldFolder(calls, opened.fd, path)
    is Opened.Failed -> throw if (opened.errno in MOVED_ERRNOS) LevelMoved(path) else calls.failure(opened.errno, path)
}

/** A [HeldFolder] open as [fd], at [path], each name read and removed relative to it. */
private class FdHeldFolder(
    private val calls: FfmFiles,
    private val fd: Int,
    private val path: Path,
) : HeldFolder {
    override fun list(): List<String> {
        // The stream takes over the descriptor it is made from, so it gets one of its own, read from the start.
        val own = when (val opened = calls.openAt(fd, ".", OpenFlag.RDONLY.bit or OpenFlag.CLOEXEC.bit)) {
            is Opened.Fd -> opened.fd
            is Opened.Failed -> throw calls.failure(opened.errno, path)
        }
        val stream = try {
            calls.folderStreamOf(own, path)
        } catch (e: Exception) {
            calls.close(own)
            throw e
        }
        try {
            return calls.readNames(stream, path)
        } finally {
            calls.closeFolderStream(stream)
        }
    }

    override fun child(name: String): HeldFolder = openHeld(calls, fd, name, Path(path, name))

    override fun remove(
        name: String,
        folder: Boolean,
    ) = calls.removeAt(fd, name, folder, about = Path(path, name))

    override fun close() {
        calls.close(fd)
    }
}
