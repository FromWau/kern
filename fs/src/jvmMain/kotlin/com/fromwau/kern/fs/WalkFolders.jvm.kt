package com.fromwau.kern.fs

import com.fromwau.kern.path.Path

internal actual fun openFolder(
    path: Path,
    followLast: Boolean,
    toList: Boolean,
): OpenFolder? = FfmFiles.calls().posix.openFolder(path, followLast, toList)

internal actual fun foldersPastLimitOrNull(): FolderOpener? = null
