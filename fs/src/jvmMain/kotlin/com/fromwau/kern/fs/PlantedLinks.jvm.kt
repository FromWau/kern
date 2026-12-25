package com.fromwau.kern.fs

import com.fromwau.kern.ffm.LINUX_O_PATH
import com.fromwau.kern.ffm.OpenFlag
import com.fromwau.kern.host.Errno
import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.hostOs
import com.fromwau.kern.host.valueHere
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path

// macOS has no O_PATH to hold a link by, so it is looked up by its path, as native does there.
internal actual val systemLinkOwners: LinkOwners? = if (hostOs is HostOs.Apple) linksByPath else HeldLinks

private val linksByPath: LinkOwners
    get() = LinkOwnersByPath(
        own = { FfmFiles.calls().posix.statusOf(it, followLinks = false).toEntryOwner() },
        followed = { FfmFiles.calls().posix.statusOf(it, followLinks = true).toEntryOwner() },
    )

/** [LinkOwners] from the link held open, in the folder it was opened in, which no other program can replace. */
private object HeldLinks : LinkOwners {
    override val me: Long? get() = currentUserId()

    override fun linkAt(path: Path): OwnedLink? {
        val calls = FfmFiles.calls().posix
        val folder = calls.held(calls.workingDirectory, path.folderOrDot().toOsString(), OpenFlag.DIRECTORY, path)
        try {
            val link = try {
                calls.held(folder, path.nameOrEmpty(), OpenFlag.NOFOLLOW, path)
            } catch (e: OsCallFailure) {
                if (e.errno == Errno.ENOENT.valueHere()) return null else throw e
            }
            try {
                val owner = calls.ownerOf(link, path)
                if (owner.type != FileType.Symlink) return null
                val target = calls.linkTargetIn(link, OsString(""), about = path)
                return OwnedLink(target, owner.user, calls.ownerOf(folder, path))
            } finally {
                calls.close(link)
            }
        } finally {
            calls.close(folder)
        }
    }

    override fun ownKeyAt(path: Path): FileKey =
        FfmFiles.calls().posix.statusOf(path, followLinks = false).key

    private fun PosixCalls.ownerOf(
        descriptor: Int,
        about: Path,
    ): EntryOwner = statusOf(descriptor).orThrow(this, about).toEntryOwner()

    /** [name] in [folder], held as [how] says without opening it to read, or throws why not. */
    private fun PosixCalls.held(
        folder: Int,
        name: OsString,
        how: OpenFlag,
        about: Path,
    ): Int {
        val opened = openAt(folder, name, LINUX_O_PATH or how.bit or OpenFlag.CLOEXEC.bit)
        return if (opened < 0) throw failure(-opened, about) else opened
    }
}
