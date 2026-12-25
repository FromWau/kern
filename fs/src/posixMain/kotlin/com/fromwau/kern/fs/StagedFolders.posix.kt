package com.fromwau.kern.fs

import com.fromwau.kern.path.Path

internal actual fun renameNoReplace(
    from: Path,
    to: Path,
): NoReplaceRename =
    NativeCalls.renameNoReplaceAt(WORKING_DIRECTORY, from.toOsString(), to.toOsString(), about = from)
