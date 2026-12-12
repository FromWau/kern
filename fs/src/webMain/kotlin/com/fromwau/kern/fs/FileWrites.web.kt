package com.fromwau.kern.fs

import kotlinx.io.files.Path

internal actual fun whyNotDeleted(
    path: Path,
    failure: Exception,
): Exception? = TODO("Node: Task 2")

internal actual fun createFolder(
    path: Path,
    mode: Int,
): FolderMade = TODO("Node: Task 2")
