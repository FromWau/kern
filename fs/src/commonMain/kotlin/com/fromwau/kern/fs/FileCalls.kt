package com.fromwau.kern.fs

import kotlinx.io.RawSource
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem

/** The listing, removal, rename and plain read calls fs makes by path, which each throw what the platform said. */
internal interface FileCalls {
    /** The bytes of the file at [path], for a read that needs none of [openFileSource]'s checks. */
    fun source(path: Path): RawSource = SystemFileSystem.source(path)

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

/** What one read of a folder stream gave. */
internal sealed interface FolderRead {
    data class Entry(val name: String) : FolderRead

    data object End : FolderRead

    /** The read failed with [errno]. */
    data class Failed(val errno: Int) : FolderRead
}

/** The names [read] gives until the end, `.` and `..` left out; throws [failure] of the errno a read failed with. */
internal inline fun folderNames(
    read: () -> FolderRead,
    failure: (errno: Int) -> Exception,
): List<String> {
    val names = mutableListOf<String>()
    while (true) {
        when (val next = read()) {
            is FolderRead.Entry -> if (!next.name.isDotName()) names += next.name
            FolderRead.End -> return names
            is FolderRead.Failed -> throw failure(next.errno)
        }
    }
}
