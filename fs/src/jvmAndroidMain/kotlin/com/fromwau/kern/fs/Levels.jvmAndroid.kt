package com.fromwau.kern.fs

import com.fromwau.kern.ffm.OpenFlag
import kotlinx.io.files.Path

// A writer reaches each folder by its path here; Android has no call that opens a name inside an open folder.
internal actual fun openLevel(path: Path): Level = openPathLevel(path)

/**
 * How a held folder is opened: never through a link at its name, and never handed to a child process. Android's
 * OsConstants has no O_DIRECTORY at any API level, so every flag comes from [OpenFlag].
 */
internal val FOLDER_OPEN: Int
    get() = OpenFlag.RDONLY.bit or OpenFlag.DIRECTORY.bit or OpenFlag.NOFOLLOW.bit or OpenFlag.CLOEXEC.bit
