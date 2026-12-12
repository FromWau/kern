package com.fromwau.kern.fs

import com.fromwau.kern.text.InternalKernApi
import kotlin.time.Instant
import kotlinx.io.files.Path

internal actual fun fileInfoAt(path: Path): FileInfo = TODO("Node: Task 2")

internal actual fun ownFileInfoAt(path: Path): FileInfo = TODO("Node: Task 2")

internal actual fun ownFileTypeAt(path: Path): FileType? = TODO("Node: Task 2")

@InternalKernApi
public actual fun setLastModified(
    path: Path,
    time: Instant,
): Unit = TODO("Node: Task 4")
