package com.fromwau.kern.fs

import kotlinx.io.files.Path

internal actual fun copyAttributes(
    from: Path,
    to: Path,
): Boolean = TODO("Node: Task 4")

internal actual fun fileIdentity(path: Path): FileIdentity? = TODO("Node: Task 4")

internal actual fun isSameFile(
    first: Path,
    second: Path,
): Boolean = TODO("Node: Task 4")

internal actual fun syncDirectory(directory: Path): Exception? = TODO("Node: Task 4")

internal actual val renameReplacesAtomically: Boolean
    get() = TODO("Node: Task 4")
