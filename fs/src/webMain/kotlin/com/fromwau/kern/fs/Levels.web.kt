package com.fromwau.kern.fs

import com.fromwau.kern.path.Path

// Node has no call that opens a name inside an open folder, so a folder being removed is reached by its path.
internal actual fun holdFolder(path: Path): HeldFolder = holdFolderByPath(path)

// A folder cannot be held open from Node, so a writer holds nothing.
internal actual fun pinFolder(path: Path): FolderPin = FolderPin(key = null) {}

// Node has no call that opens a name inside an open folder, so a writer reaches each folder by its path.
internal actual fun openLevel(path: Path): Level = openPathLevel(path)
