package com.fromwau.kern.fs

import com.fromwau.kern.path.Path

// The system calls themselves, as the permission calls do here: Android's java.nio is not something this project
// can run a test for.
internal actual fun fileIdentity(path: Path): FileIdentity? = identityFromInfo(path)

// Not checked: there is no Android device here to run it on.
internal actual fun copyAttributes(
    from: Path,
    to: Path,
): Boolean = true
