package com.fromwau.kern.fs

import com.fromwau.kern.path.Path

// No call here opens a name inside an open folder, so a writer reaches each folder by its path.
internal actual fun openLevel(path: Path): Level = openPathLevel(path)

// No call here opens a name inside an open folder, so a folder being removed is reached by its path.
internal actual fun holdFolder(path: Path): HeldFolder = holdFolderByPath(path)

// A folder held open on Windows can be neither removed nor renamed, so a writer holds nothing.
internal actual fun pinFolder(path: Path): FolderPin = FolderPin(key = null) {}
