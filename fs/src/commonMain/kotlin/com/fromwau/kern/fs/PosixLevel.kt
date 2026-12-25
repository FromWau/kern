package com.fromwau.kern.fs

import com.fromwau.kern.host.Errno
import com.fromwau.kern.host.valueHere
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Result

/** [openLevel] through these calls: opened name by name, never through a link, from the root, so none is on the way. */
internal fun PosixCalls.openLevel(path: Path): Level {
    val root = openInPlace(workingDirectory, OsString("/"), traversalOpen, path)
    val opened = path.steps().fold(root) { folder, name ->
        try {
            openInPlace(folder, name, traversalOpen, path)
        } finally {
            close(folder)
        }
    }
    return PosixLevel(this, opened, path)
}

/** A [Level] held open as [descriptor], every name opened in it relative to it, never through a link. */
private class PosixLevel(
    private val calls: PosixCalls,
    private val descriptor: Int,
    override val path: Path,
) : Level {
    override fun pathOf(name: OsString): Path = path / name

    private fun opening(name: OsString): Opening =
        Opening(calls, pathOf(name), descriptor, name, followLinks = false)

    /** Throws why [answer], from a call on [name], failed, where it did. */
    private fun check(
        answer: Int,
        name: OsString,
    ) {
        calls.failureOrNull(answer, about = pathOf(name))?.let { throw it }
    }

    override fun openSource(
        name: OsString,
        streams: Boolean,
    ): FileSource = opening(name).openSource(streams)

    override fun openSink(
        name: OsString,
        append: Boolean,
        permissions: Int?,
        newMode: Int,
    ): FileSink = opening(name).openSink(append, permissions, newMode)

    override fun checkWritable(name: OsString) = opening(name).checkWritable()

    override fun createHeldFile(
        name: OsString,
        permissions: Int?,
        newMode: Int,
    ): HeldFile = opening(name).createHeldFile(permissions, newMode)

    override fun permissionBits(name: OsString): Int = ownStatus(name).mode and PERMISSION_BITS

    override fun copyGroup(
        from: OsString,
        to: OsString,
    ): Boolean {
        val source = lookAt(from).orNull() ?: return false
        val copy = lookAt(to).orNull() ?: return false
        // Asked only when the groups differ: a file system without groups, such as FAT, refuses any chown.
        return source.group == copy.group || calls.changeGroupAt(descriptor, to, source.group) == 0
    }

    override fun backUp(
        from: OsString,
        to: OsString,
        ownerOnly: Boolean,
    ): HeldFile = copyFile(from, to, ownerOnly)

    override fun rename(
        from: OsString,
        to: OsString,
    ) = check(calls.renameAt(descriptor, from, descriptor, to), from)

    override fun delete(name: OsString) {
        val removed = calls.removeAt(descriptor, name, isFolder = false)
        if (-removed != notFound) check(removed, name)
    }

    override fun isGone(name: OsString): Boolean = (lookAt(name) as? Answer.Failed)?.errno == notFound

    override fun sync(): Exception? {
        val synced = if (calls.traversalReads) descriptor else calls.reopenReadable(descriptor)
        val answer = if (synced < 0) synced else calls.sync(synced)
        if (synced >= 0 && synced != descriptor) calls.close(synced)
        return calls.failureOrNull(answer, about = path)
    }

    override fun list(): List<OsString> {
        if (calls.traversalReads) return calls.namesIn(descriptor).orThrow(calls, about = path)
        val reopened = calls.reopenReadable(descriptor)
        if (reopened < 0) throw calls.failure(-reopened, about = path)
        try {
            return calls.namesIn(reopened).orThrow(calls, about = path)
        } finally {
            calls.close(reopened)
        }
    }

    override fun info(): FileInfo = calls.infoOf(descriptor, path)

    override fun key(): FileKey = calls.statusOf(descriptor).orThrow(calls, about = path).key

    override fun typeOf(name: OsString): FileType? {
        val looked = lookAt(name)
        if (looked is Answer.Failed && looked.errno == notFound) return null
        return looked.orThrow(calls, about = pathOf(name)).type
    }

    override fun infoOf(name: OsString): FileInfo = ownStatus(name).toFileInfo(calls.user)

    private fun lookAt(name: OsString): Answer<PosixStatus> = calls.statusAt(descriptor, name, followLast = false)

    /** The status of [name] itself, throwing why it could not be looked up. */
    private fun ownStatus(name: OsString): PosixStatus = lookAt(name).orThrow(calls, about = pathOf(name))

    override fun child(name: OsString): Level {
        val folder = pathOf(name)
        return PosixLevel(calls, calls.openInPlace(descriptor, name, calls.traversalOpen, folder), folder)
    }

    override fun makeFolder(
        name: OsString,
        mode: Int,
    ): Boolean = calls
        .folderMade(calls.makeFolderAt(descriptor, name, mode), about = pathOf(name))
        .madeOrThere { typeOf(name) == FileType.Directory }

    override fun readLinkTarget(name: OsString): OsString = calls.linkTargetIn(descriptor, name, about = pathOf(name))

    override fun createLink(
        name: OsString,
        target: Path,
    ) = check(calls.symlinkAt(target.toOsString(), descriptor, name), name)

    override fun remove(
        name: OsString,
        folder: Boolean,
    ) = check(calls.removeAt(descriptor, name, folder), name)

    override fun move(
        from: OsString,
        to: Level,
        toName: OsString,
    ) = check(calls.renameAt(descriptor, from, (to as PosixLevel).descriptor, toName), from)

    override fun renameNoReplace(
        from: OsString,
        to: OsString,
    ): NoReplaceRename = calls.renameNoReplaceAt(descriptor, from, to, about = pathOf(from))

    override fun openAppend(
        name: OsString,
        permissions: Int?,
        newMode: Int,
    ): Result<AppendFile, FileError> = opening(name).openAppend(permissions, newMode)

    override fun tryLock(
        name: OsString,
        permissions: Int?,
        newMode: Int,
    ): OsLock = opening(name).tryLock(permissions, newMode)

    override fun close() = calls.close(descriptor)
}

private val notFound: Int? = Errno.ENOENT.valueHere()

/** What [answer] from making the folder [about] came to. */
internal fun PosixCalls.folderMade(
    answer: Int,
    about: Path,
): FolderMade = failureOrNull(answer, about)?.let { FolderMade.Refused(it) } ?: FolderMade.Made
