package com.fromwau.kern.fs

import com.fromwau.kern.ffm.AT_FDCWD
import com.fromwau.kern.ffm.OpenFlag
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.encodedBytes

internal actual fun openFolder(
    path: Path,
    followLast: Boolean,
    toList: Boolean,
): OpenFolder? = openFolderIn(FfmFiles.calls(), AT_FDCWD, path, followLast, toList)

private fun openFolderIn(
    calls: FfmFiles,
    folder: Int,
    path: Path,
    followLast: Boolean,
    toList: Boolean,
): OpenFolder {
    val flags = if (toList) FOLDER_OPEN else PIN_OPEN
    val following = if (followLast) flags and OpenFlag.NOFOLLOW.bit.inv() else flags
    return when (val opened = calls.openAt(folder, path.encodedBytes(), following)) {
        is Opened.Fd -> FdFolder(calls, opened.fd, path)
        is Opened.Failed -> throw calls.failure(opened.errno, path)
    }
}

/** An [OpenFolder] open as [fd], opened by [path], which names it in a failure. */
private class FdFolder(
    private val calls: FfmFiles,
    private val fd: Int,
    private val path: Path,
) : OpenFolder {
    override fun status(): EntryStatus = calls.statusOf(fd, path)

    // Read from the descriptor itself, which was just opened, so its offset is at the start.
    override fun list(): List<OsString> = calls.folderStreamOf(fd).use { calls.readNames(it, path) }

    override fun statusOf(name: OsString): EntryStatus = calls.ownStatusAt(fd, name.encodedBytes(), path / name)

    override fun infoThrough(name: OsString): FileInfo = calls.infoThroughAt(fd, name.encodedBytes(), path / name)

    override fun readLink(name: OsString): OsString = calls.readLinkAt(fd, name.encodedBytes(), path / name)

    override fun open(
        path: Path,
        followLast: Boolean,
        toList: Boolean,
    ): OpenFolder = openFolderIn(calls, fd, path, followLast, toList)

    override fun openFile(
        name: OsString,
        followLast: Boolean,
        about: Path,
    ): FileSource = calls.openSourceAt(fd, name.encodedBytes(), about, followLast, streams = false)

    override fun placeOrNull(): Path? = try {
        Path(calls.readLinkTarget(Path("/proc/self/fd/$fd"))).takeIf { it.isAbsolute }
    } catch (_: OsCallFailure) {
        null
    }

    override fun close() = calls.close(fd)
}

internal actual fun foldersPastLimitOrNull(): FolderOpener? = null
