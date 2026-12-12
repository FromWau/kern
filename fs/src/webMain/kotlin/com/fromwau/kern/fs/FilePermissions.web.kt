package com.fromwau.kern.fs

import com.fromwau.kern.text.InternalKernApi
import kotlinx.io.files.Path

internal actual fun mayExecuteAt(path: Path): Boolean = TODO("Node: Task 4")

internal actual fun permissionBits(path: Path): Int? = TODO("Node: Task 2")

@InternalKernApi
public actual fun setFilePermissions(
    path: Path,
    bits: Int,
): Unit = TODO("Node: Task 2")

internal actual fun restrictToOwner(path: Path): Unit = TODO("Node: Task 4")

internal actual fun copyGroup(
    from: Path,
    to: Path,
): Boolean = TODO("Node: Task 4")
