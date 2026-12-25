package com.fromwau.kern.fs

import com.fromwau.kern.host.effectiveUserId
import com.fromwau.kern.path.Path
import platform.posix.ENOENT
import platform.posix.O_CLOEXEC
import platform.posix.O_DIRECTORY
import platform.posix.O_NOFOLLOW
import platform.posix.close
import platform.posix.errno

internal actual val systemLinkOwners: LinkOwners? = HeldLinks

/** [LinkOwners] from the link held open, in the folder it was opened in, which no other program can replace. */
private object HeldLinks : LinkOwners {
    override val me: Long? get() = effectiveUserId

    override fun linkAt(path: Path): OwnedLink? {
        val folder = openAt(WORKING_DIRECTORY, path.folderOrDot().toOsString(), O_PATH or O_DIRECTORY or O_CLOEXEC, 0)
        if (folder < 0) throw errnoFailure(about = path)
        try {
            val link = openAt(folder, path.nameOrEmpty(), O_PATH or O_NOFOLLOW or O_CLOEXEC, 0)
            if (link < 0) return if (errno == ENOENT) null else throw errnoFailure(about = path)
            try {
                val owner = ownerOf(link, path)
                if (owner.type != FileType.Symlink) return null
                return OwnedLink(NativeCalls.linkTargetIn(link, EMPTY_NAME, about = path), owner.user, ownerOf(folder, path))
            } finally {
                close(link)
            }
        } finally {
            close(folder)
        }
    }

    override fun ownKeyAt(path: Path): FileKey = NativeCalls.statusOf(path, followLinks = false).key

    private fun ownerOf(
        descriptor: Int,
        about: Path,
    ): EntryOwner = NativeCalls.statusOf(descriptor).orThrow(NativeCalls, about).toEntryOwner()
}
