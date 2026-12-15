package com.fromwau.kern.fs

import com.fromwau.kern.path.Path

internal actual fun fileIdentity(path: Path): FileIdentity? = identityFromInfo(path)

// Copies nothing until a device test runs an attribute copy.
internal actual fun copyAttributes(
    from: Path,
    to: Path,
): Boolean = true
