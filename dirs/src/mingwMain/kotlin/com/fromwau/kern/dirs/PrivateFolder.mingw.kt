package com.fromwau.kern.dirs

import com.fromwau.kern.path.Path

/** Null: Windows has no owner and mode bits that say only this user may enter a folder. */
internal actual fun folderStatusOrNull(path: Path): FolderStatus? = null
