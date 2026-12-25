package com.fromwau.kern.fs

import com.fromwau.kern.path.Path

internal actual fun renameNoReplace(
    from: Path,
    to: Path,
): NoReplaceRename = FfmFiles.calls().renameNoReplace(from, to)
