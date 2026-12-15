package com.fromwau.kern.fs

import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import kotlinx.io.RawSource

/** The listing, removal, rename and plain read calls fs makes by path, which each throw what the platform said. */
internal interface FileCalls {
    /** The bytes of the regular file at [path], opened as [openFileSource] opens it. */
    fun source(path: Path): RawSource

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

/** This platform's [FileCalls]. */
internal expect val fileCalls: FileCalls

/** What one read of a folder stream gave. */
internal sealed interface FolderRead {
    data class Entry(val name: OsString) : FolderRead

    data object End : FolderRead

    /** The read failed with [errno]. */
    data class Failed(val errno: Int) : FolderRead
}

/** The names [read] gives until the end, `.` and `..` left out; throws [failure] of the errno a read failed with. */
internal inline fun folderNames(
    read: () -> FolderRead,
    failure: (errno: Int) -> Exception,
): List<OsString> {
    val names = mutableListOf<OsString>()
    while (true) {
        when (val next = read()) {
            is FolderRead.Entry -> if (!next.name.isDotName()) names += next.name
            FolderRead.End -> return names
            is FolderRead.Failed -> throw failure(next.errno)
        }
    }
}
