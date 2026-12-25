package com.fromwau.kern.fs

import com.fromwau.kern.ffm.AT_FDCWD
import com.fromwau.kern.ffm.LINUX_O_PATH
import com.fromwau.kern.ffm.OpenFlag
import com.fromwau.kern.host.Errno
import com.fromwau.kern.host.effectiveUserId
import com.fromwau.kern.host.valueHere
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.encodedBytes

internal actual val systemLinkOwners: LinkOwners? = HeldLinks

/** [LinkOwners] from the link held open, in the folder it was opened in, which no other program can replace. */
private object HeldLinks : LinkOwners {
    override val me: Long? get() = effectiveUserId

    override fun linkAt(path: Path): OwnedLink? {
        val calls = FfmFiles.calls()
        val folder = calls.held(AT_FDCWD, path.folderOrDot().encodedBytes(), OpenFlag.DIRECTORY, path)
        try {
            val link = try {
                calls.held(folder, path.nameOrEmpty().encodedBytes(), OpenFlag.NOFOLLOW, path)
            } catch (e: OsCallFailure) {
                if (e.errno == Errno.ENOENT.valueHere()) return null else throw e
            }
            try {
                val owner = calls.ownerOf(link, path)
                if (owner.type != FileType.Symlink) return null
                val target = calls.posix.linkTargetIn(link, OsString(""), about = path)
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

    private fun FfmFiles.ownerOf(
        descriptor: Int,
        about: Path,
    ): EntryOwner = posix.statusOf(descriptor).orThrow(posix, about).toEntryOwner()

    /** [name] in [folder], held as [how] says without opening it to read, or throws why not. */
    private fun FfmFiles.held(
        folder: Int,
        name: ByteArray,
        how: OpenFlag,
        about: Path,
    ): Int = when (val opened = openAt(folder, name, LINUX_O_PATH or how.bit or OpenFlag.CLOEXEC.bit)) {
        is Opened.Fd -> opened.fd
        is Opened.Failed -> throw failure(opened.errno, about)
    }
}
