package com.fromwau.kern.fs

import com.fromwau.kern.ffm.AT_FDCWD
import com.fromwau.kern.ffm.OpenFlag
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.encodedBytes

internal actual fun holdFolder(path: Path): HeldFolder {
    val calls = FfmFiles.calls()
    return openHeld(calls, AT_FDCWD, path.encodedBytes(), path)
}

/** The folder [name] in the folder open as [folder], at [path], held open; [LevelMoved] when no folder is there. */
private fun openHeld(
    calls: FfmFiles,
    folder: Int,
    name: ByteArray,
    path: Path,
): HeldFolder = when (val opened = calls.openAt(folder, name, FOLDER_OPEN)) {
    is Opened.Fd -> FdHeldFolder(calls, opened.fd, path)
    is Opened.Failed -> throw calls.notHeld(opened.errno, path)
}

/** Why the folder at [path] is not held, from the [errno] its open left. */
private fun FfmFiles.notHeld(
    errno: Int,
    path: Path,
): Exception = if (errno.meansFolderMoved()) LevelMoved(path) else failure(errno, path)

internal actual fun holdDescriptor(
    at: Path,
    about: Path,
): HeldDescriptor {
    val calls = FfmFiles.calls()
    return when (val opened = calls.openAt(AT_FDCWD, at.encodedBytes(), PIN_OPEN)) {
        is Opened.Fd -> HeldDescriptor(opened.fd) { calls.close(opened.fd) }
        is Opened.Failed -> throw calls.notHeld(opened.errno, about)
    }
}

internal actual fun holdFile(
    at: Path,
    flags: Int,
    mode: Int,
): FileHold {
    val calls = FfmFiles.calls()
    return when (val opened = calls.openAt(AT_FDCWD, at.encodedBytes(), flags or OpenFlag.CLOEXEC.bit, mode)) {
        is Opened.Fd -> FileHold.Held(HeldDescriptor(opened.fd) { calls.close(opened.fd) })
        is Opened.Failed -> FileHold.Refused(opened.errno, calls.reason(opened.errno))
    }
}

/** A [HeldFolder] open as [fd], at [path], each name read and removed relative to it. */
private class FdHeldFolder(
    private val calls: FfmFiles,
    private val fd: Int,
    private val path: Path,
) : HeldFolder {
    override fun list(): List<OsString> {
        // A read moves its descriptor's offset, so each listing reads one of its own from the start.
        val flags = OpenFlag.RDONLY.bit or OpenFlag.CLOEXEC.bit
        val own = when (val opened = calls.openAt(fd, CURRENT_DIR.encodedBytes(), flags)) {
            is Opened.Fd -> opened.fd
            is Opened.Failed -> throw calls.failure(opened.errno, path)
        }
        val stream = calls.posix.folderStreamOf(own)
        try {
            return calls.readNames(stream, path)
        } finally {
            calls.closeFolderStream(stream)
        }
    }

    override fun child(name: OsString): HeldFolder = openHeld(calls, fd, name.encodedBytes(), path / name)

    override fun remove(
        name: OsString,
        folder: Boolean,
    ) = calls.removeAt(fd, name.encodedBytes(), folder, about = path / name)

    override fun close() {
        calls.close(fd)
    }
}

internal actual fun pinFolder(path: Path): FolderPin {
    val calls = FfmFiles.calls()
    return when (val opened = calls.openAt(AT_FDCWD, path.encodedBytes(), PIN_OPEN)) {
        is Opened.Fd -> {
            val key = try {
                calls.keyOf(opened.fd, path)
            } catch (e: Exception) {
                calls.close(opened.fd)
                throw e
            }
            FolderPin(key) { calls.close(opened.fd) }
        }
        is Opened.Failed -> throw calls.notHeld(opened.errno, path)
    }
}
