package com.fromwau.kern.fs

import com.fromwau.kern.path.Path
import com.fromwau.kern.path.toNodeBuffer

internal actual fun renameOver(
    from: Path,
    to: Path,
) = nodeCall(from) { nodeFs.renameSync(from.toNodeBuffer(), to.toNodeBuffer()) }
