package com.fromwau.kern.fs

import kotlinx.io.files.Path

// Android has no call that opens a name inside an open folder, so a folder is reached by its path.
internal actual fun holdFolder(path: Path): HeldFolder = holdFolderByPath(path)
