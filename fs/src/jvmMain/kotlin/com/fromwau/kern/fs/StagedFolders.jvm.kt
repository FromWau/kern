package com.fromwau.kern.fs

import com.fromwau.kern.path.Path

internal actual fun renameNoReplace(
    from: Path,
    to: Path,
): NoReplaceRename {
    val calls = FfmFiles.calls().posix
    return calls.renameNoReplaceAt(calls.workingDirectory, from.toOsString(), to.toOsString(), about = from)
}
