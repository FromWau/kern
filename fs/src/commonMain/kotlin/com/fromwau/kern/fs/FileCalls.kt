package com.fromwau.kern.fs

import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem

/** The listing, removal and rename calls fs makes by path, which each throw what the platform said. */
internal interface FileCalls {
    fun list(folder: Path): Collection<Path>

    fun delete(
        path: Path,
        mustExist: Boolean,
    )

    fun move(
        from: Path,
        to: Path,
    )
}

/** kotlinx-io's own calls, which take any path the platform does. */
internal object KotlinxFileCalls : FileCalls {
    override fun list(folder: Path): Collection<Path> = SystemFileSystem.list(folder)

    override fun delete(
        path: Path,
        mustExist: Boolean,
    ) = SystemFileSystem.delete(path, mustExist)

    override fun move(
        from: Path,
        to: Path,
    ) = SystemFileSystem.atomicMove(from, to)
}

/** The calls this platform's paths need: kotlinx-io's, except on Windows native, whose kotlinx-io calls are ANSI. */
internal expect val fileCalls: FileCalls
