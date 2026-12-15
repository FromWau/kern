package com.fromwau.kern.fs

import com.fromwau.kern.path.Path

// On Windows a junction reads as a Symlink too, since either can lead a walk back up.
internal actual fun isSymlink(path: Path): Boolean = try {
    ownFileTypeAt(path) == FileType.Symlink
} catch (_: Exception) {
    false
}
