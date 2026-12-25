package com.fromwau.kern.fs

import com.fromwau.kern.path.Path

internal actual fun createFolder(
    path: Path,
    mode: Int,
): FolderMade = FfmFiles.calls().posix.makeFolder(path, mode)
