package com.fromwau.kern.fs

import com.fromwau.kern.ffm.OpenFlag
import com.fromwau.kern.path.Path

// A writer reaches each folder by its path here; Android has no call that opens a name inside an open folder.
internal actual fun openLevel(path: Path): Level = openPathLevel(path)

/**
 * How a held folder is opened: never through a link at its name, and never handed to a child process. Android's
 * OsConstants has no O_DIRECTORY at any API level, so every flag comes from [OpenFlag].
 */
internal val FOLDER_OPEN: Int
    get() = OpenFlag.RDONLY.bit or OpenFlag.DIRECTORY.bit or OpenFlag.NOFOLLOW.bit or OpenFlag.CLOEXEC.bit

/** How [pinFolder] opens a folder: as Rust's `Dir::open_for_traversal` does on Linux, which needs no read permission. */
internal val PIN_OPEN: Int
    get() = OpenFlag.PATH.bit or OpenFlag.DIRECTORY.bit or OpenFlag.NOFOLLOW.bit or OpenFlag.CLOEXEC.bit
