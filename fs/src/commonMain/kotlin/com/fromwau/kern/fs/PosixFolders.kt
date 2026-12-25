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

/** The names in the folder at [path], links followed, or throws why it could not be listed. */
internal fun PosixCalls.namesAt(path: Path): List<OsString> {
    val opened = reaching(path, followLast = true) { folder, name -> openAt(folder, name, listOpen and noFollow.inv()) }
    if (opened < 0) throw failure(-opened, about = path)
    try {
        return namesIn(opened).orThrow(this, about = path)
    } finally {
        close(opened)
    }
}

/** [holdFolder] through these calls. */
internal fun PosixCalls.holdFolder(path: Path): HeldFolder = held(workingDirectory, path.toOsString(), path)

private fun PosixCalls.held(
    folder: Int,
    name: OsString,
    path: Path,
): HeldFolder = PosixHeldFolder(this, openInPlace(folder, name, listOpen, path), path)

/** [pinFolder] through these calls. */
internal fun PosixCalls.pinFolder(path: Path): FolderPin {
    val opened = openInPlace(workingDirectory, path.toOsString(), traversalOpen, path)
    val key = try {
        statusOf(opened).orThrow(this, about = path).key
    } catch (e: OsCallFailure) {
        close(opened)
        throw e
    }
    return FolderPin(key) { close(opened) }
}

/** The folder [name] in [folder], at [path], opened with [flags]; throws [LevelMoved] when no folder is there. */
private fun PosixCalls.openInPlace(
    folder: Int,
    name: OsString,
    flags: Int,
    path: Path,
): Int {
    val opened = openAt(folder, name, flags)
    if (opened >= 0) return opened
    throw if ((-opened).meansFolderMoved()) LevelMoved(path) else failure(-opened, about = path)
}

/** A [HeldFolder] open as [descriptor], at [path], each name read and removed relative to it. */
private class PosixHeldFolder(
    private val calls: PosixCalls,
    private val descriptor: Int,
    private val path: Path,
) : HeldFolder {
    override fun list(): List<OsString> = calls.namesIn(descriptor).orThrow(calls, about = path)

    override fun child(name: OsString): HeldFolder = calls.held(descriptor, name, path / name)

    override fun remove(
        name: OsString,
        folder: Boolean,
    ) {
        calls.failureOrNull(calls.removeAt(descriptor, name, folder), about = path / name)?.let { throw it }
    }

    override fun close() = calls.close(descriptor)
}

/** [renameNoReplace] of [from] to [to] in the folder open as [folder], [about] naming the file in a failure. */
internal fun PosixCalls.renameNoReplaceAt(
    folder: Int,
    from: OsString,
    to: OsString,
    about: Path,
): NoReplaceRename {
    val answer = renameExclusiveAt(folder, from, to)
    return if (answer < 0) noReplaceFailure(-answer) { failure(-answer, about) } else NoReplaceRename.Renamed
}
