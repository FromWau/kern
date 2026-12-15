package com.fromwau.kern.fs

import com.fromwau.kern.host.NativeUnavailable
import com.fromwau.kern.host.isNode
import com.fromwau.kern.path.Path

// Node has files; a browser page has none.
internal actual fun unsupportedHere(path: Path): FileError.Unsupported? =
    if (isNode()) null else FileError.Unsupported(path, NativeUnavailable.Browser)
