@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.fs

import com.fromwau.kern.path.Path
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import platform.posix.stat

// O_SYMLINK holds a link, but freadlink, which reads a held one, came only with macOS 13 and iOS 16.
internal actual val systemLinkOwners: LinkOwners? = LinkOwnersByPath(
    own = { ownerAt(it, ::ownStatus) },
    followed = { ownerAt(it, ::statusFollowed) },
)

private fun ownerAt(
    path: Path,
    look: (Path, stat) -> Int,
): EntryOwner = memScoped {
    val info = alloc<stat>()
    if (look(path, info) != 0) throw errnoFailure(about = path)
    info.toEntryOwner()
}
