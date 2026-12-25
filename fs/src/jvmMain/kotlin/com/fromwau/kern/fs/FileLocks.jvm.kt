package com.fromwau.kern.fs

import com.fromwau.kern.path.Path

internal actual fun holderPidOf(
    lockFile: Path,
    key: FileKey,
    followLinks: Boolean,
): Long? = FfmFiles.calls().lockHolder(lockFile, key, followLinks)
