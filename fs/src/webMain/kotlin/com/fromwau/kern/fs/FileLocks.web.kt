package com.fromwau.kern.fs

import com.fromwau.kern.text.InternalKernApi
import kotlinx.io.files.Path

internal actual fun tryOsLock(
    lockFile: Path,
    permissions: Int?,
    newMode: Int,
): OsLock = TODO("Node: Task 5")

@InternalKernApi
public actual fun fileKeyOrNull(path: Path): FileKey? =
    if (unsupportedHere(path) != null) null else TODO("Node: Task 4")

internal actual fun sleepMillis(millis: Long): Boolean = TODO("Node: Task 5")

internal actual fun printToStandardError(text: String): Unit = TODO("Node: Task 5")
