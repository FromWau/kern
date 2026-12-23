package com.fromwau.kern.fs

import com.fromwau.kern.path.Path

// macOS keeps an ACL outside its attributes and lists its own attributes on many files: unchecked until it can be run.
internal actual fun carriesAttributes(path: Path): Boolean = false

internal actual fun copyAttributes(
    from: Path,
    to: Path,
): Boolean = true

// Apple's lists do not change what the mode says of the group. One that denies someone is not seen: the call that reads
// it is in no binding of Kotlin/Native's.
internal actual fun accessListOf(descriptor: Int): AccessList? = null
