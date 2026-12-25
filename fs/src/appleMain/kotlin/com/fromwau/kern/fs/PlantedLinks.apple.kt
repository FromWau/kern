package com.fromwau.kern.fs

// O_SYMLINK holds a link, but freadlink, which reads a held one, came only with macOS 13 and iOS 16.
internal actual val systemLinkOwners: LinkOwners? = LinkOwnersByPath(
    own = { NativeCalls.statusOf(it, followLinks = false).toEntryOwner() },
    followed = { NativeCalls.statusOf(it, followLinks = true).toEntryOwner() },
)
