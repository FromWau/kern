package com.fromwau.kern.fs

import com.fromwau.kern.path.Path

internal actual fun createFolder(
    path: Path,
    mode: Int,
): FolderMade = NativeCalls.makeFolder(path, mode)
