package com.fromwau.kern.fs

import com.fromwau.kern.path.Path

// android.system.Os has no call that asks who holds a lock.
internal actual fun holderPidOf(
    lockFile: Path,
    key: FileKey,
    followLinks: Boolean,
): Long? = null
