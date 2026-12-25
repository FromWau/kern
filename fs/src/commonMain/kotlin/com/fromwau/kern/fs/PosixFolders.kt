package com.fromwau.kern.fs

import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path

/** Opens the file [name] in the folder open as [folder] for reading, as [OpenFolder.openFile] does. */
internal typealias OpenFileIn = (folder: Int, name: OsString, followLast: Boolean, about: Path) -> FileSource

/** [openFolder] through these calls, [path] read from the folder open as [from] and its files opened by [openFile]. */
internal fun PosixCalls.openFolder(
    path: Path,
    followLast: Boolean,
    toList: Boolean,
    from: Int = workingDirectory,
    openFile: OpenFileIn,
): OpenFolder {
    val flags = if (toList) listOpen else searchOpen
    val opened = if (followLast) {
        reaching(path, followLast = true, from) { folder, name -> openAt(folder, name, flags and noFollow.inv()) }
    } else {
        openAt(from, path.toOsString(), flags)
    }
    if (opened < 0) throw failure(-opened, about = path)
    return PosixFolder(this, opened, path, openFile)
}

/** An [OpenFolder] open as [descriptor], opened by [path], which names it in a failure. */
private class PosixFolder(
    private val calls: PosixCalls,
    private val descriptor: Int,
    private val path: Path,
    private val openFile: OpenFileIn,
) : OpenFolder {
    override fun status(): EntryStatus = calls.statusOf(descriptor).entryStatus(path)

    override fun list(): List<OsString> = calls.namesIn(descriptor).orThrow(calls, about = path)

    override fun statusOf(name: OsString): EntryStatus =
        calls.statusAt(descriptor, name, followLast = false).entryStatus(path / name)

    override fun infoThrough(name: OsString): FileInfo =
        calls.lookUp(Path(name), followLinks = true, from = descriptor)
            .orThrow(calls, path / name)
            .toFileInfo(calls.user)

    override fun readLink(name: OsString): OsString = calls.linkTargetIn(descriptor, name, about = path / name)

    override fun openFile(
        name: OsString,
        followLast: Boolean,
        about: Path,
    ): FileSource = openFile(descriptor, name, followLast, about)

    override fun open(
        path: Path,
        followLast: Boolean,
        toList: Boolean,
    ): OpenFolder = calls.openFolder(path, followLast, toList, from = descriptor, openFile)

    override fun placeOrNull(): Path? = calls.placeOf(descriptor)

    override fun close() = calls.close(descriptor)

    private fun Answer<PosixStatus>.entryStatus(about: Path): EntryStatus {
        val status = orThrow(calls, about)
        return EntryStatus(status.toFileInfo(calls.user), status.key)
    }
}
