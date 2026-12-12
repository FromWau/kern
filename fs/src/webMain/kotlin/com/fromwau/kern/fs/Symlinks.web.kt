package com.fromwau.kern.fs

import com.fromwau.kern.text.InternalKernApi
import kotlinx.io.files.Path

internal actual fun createLink(
    path: Path,
    target: Path,
): Exception? = TODO("Node: Task 3")

internal actual fun isSymlink(path: Path): Boolean = TODO("Node: Task 3")

internal actual fun readLinkText(path: Path): String = TODO("Node: Task 3")

internal actual fun deleteLink(path: Path): Exception? = TODO("Node: Task 3")

internal actual fun moveLink(
    path: Path,
    target: Path,
): Exception? = TODO("Node: Task 3")

internal actual fun realPath(path: Path): Path = TODO("Node: Task 3")

@InternalKernApi
public actual fun Path.systemName(): String = TODO("Node: Task 3")
