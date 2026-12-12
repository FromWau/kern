package com.fromwau.kern.fs

import kotlinx.io.files.Path

// Read before the gate, so a browser reaches the gate rather than a Node call.
internal actual val fileCalls: FileCalls = object : FileCalls {
    override fun list(folder: Path): Collection<Path> = TODO("Node: Task 2")

    override fun delete(
        path: Path,
        mustExist: Boolean,
    ): Unit = TODO("Node: Task 2")

    override fun move(
        from: Path,
        to: Path,
    ): Unit = TODO("Node: Task 2")
}
