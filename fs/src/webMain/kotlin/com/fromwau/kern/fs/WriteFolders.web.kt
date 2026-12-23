package com.fromwau.kern.fs

import com.fromwau.kern.path.Path

internal actual fun renameOver(
    from: Path,
    to: Path,
) = moveReplacing(from, to)
