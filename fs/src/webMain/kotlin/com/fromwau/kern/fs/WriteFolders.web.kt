package com.fromwau.kern.fs

import kotlinx.io.files.Path

internal actual fun renameOver(
    from: Path,
    to: Path,
) = nodeCall(from) { nodeFs.renameSync(from.toString(), to.toString()) }
