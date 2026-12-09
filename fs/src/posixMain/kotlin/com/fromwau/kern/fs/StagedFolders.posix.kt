package com.fromwau.kern.fs

import kotlinx.io.files.Path

internal actual fun renameNoReplace(
    from: Path,
    to: Path,
): NoReplaceRename = renameNoReplaceAt(WORKING_DIRECTORY, from.toString(), to.toString(), about = from)
