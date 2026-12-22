package com.fromwau.kern.fs

import android.system.Os
import com.fromwau.kern.path.Path

// Os holds a link with O_PATH but has no readlinkat to read a held one, and the link in /proc to it names its path.
internal actual val systemLinkOwners: LinkOwners? = LinkOwnersByPath(
    own = { ownerAt(it, followLinks = false) },
    followed = { ownerAt(it, followLinks = true) },
)

private fun ownerAt(
    path: Path,
    followLinks: Boolean,
): EntryOwner = byOsOrNio(
    path,
    followLast = followLinks,
    os = { text ->
        val stat = osCall(path) { if (followLinks) Os.stat(text) else Os.lstat(text) }
        EntryOwner(
            type = fileTypeOfMode(stat.st_mode),
            key = stat.fileKey(),
            user = stat.st_uid.toUInt().toLong(),
            mode = stat.st_mode and PERMISSION_BITS,
        )
    },
    nio = { nioOwner(it, followLinks) },
)
