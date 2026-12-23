@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.fs

import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import platform.posix.O_NOFOLLOW
import platform.posix.close
import platform.posix.fstat
import platform.posix.stat

internal actual fun openFolder(
    path: Path,
    followLast: Boolean,
    toList: Boolean,
): OpenFolder? = openFolderIn(WORKING_DIRECTORY, path, followLast, toList)

private fun openFolderIn(
    folder: Int,
    path: Path,
    followLast: Boolean,
    toList: Boolean,
): OpenFolder {
    val flags = if (toList) READABLE_OPEN or O_NOFOLLOW else SEARCH_OPEN
    val opened = if (followLast) {
        val following = flags and O_NOFOLLOW.inv()
        reaching(
            path,
            followLast = true,
            from = folder,
            direct = { openAt(folder, path.toOsString(), following, 0) },
            held = { parent, name -> openAt(parent, name, following, 0) },
        )
    } else {
        openAt(folder, path.toOsString(), flags, 0)
    }
    if (opened < 0) throw errnoFailure(about = path)
    return DescriptorFolder(opened, path)
}

/** An [OpenFolder] open as [descriptor], opened by [path], which names it in a failure. */
private class DescriptorFolder(
    private val descriptor: Int,
    private val path: Path,
) : OpenFolder {
    override fun status(): EntryStatus = memScoped {
        val info = alloc<stat>()
        if (fstat(descriptor, info.ptr) != 0) throw errnoFailure(about = path)
        info.entryStatus()
    }

    override fun list(): List<OsString> = namesInHeld(descriptor, readable = true, about = path)

    override fun statusOf(name: OsString): EntryStatus = memScoped {
        val info = alloc<stat>()
        if (statusAt(descriptor, name, info.ptr) != 0) throw errnoFailure(about = path / name)
        info.entryStatus()
    }

    override fun infoThrough(name: OsString): FileInfo = memScoped {
        val info = alloc<stat>()
        if (statusThroughAt(descriptor, name, info.ptr) != 0) throw errnoFailure(about = path / name)
        info.toFileInfo()
    }

    override fun readLink(name: OsString): OsString = readLinkIn(descriptor, name, about = path / name)

    override fun open(
        path: Path,
        followLast: Boolean,
        toList: Boolean,
    ): OpenFolder = openFolderIn(descriptor, path, followLast, toList)

    override fun openFile(
        name: OsString,
        followLast: Boolean,
        about: Path,
    ): FileSource = openSourceAt(Opening(about, descriptor, name, followLinks = followLast))

    override fun placeOrNull(): Path? = placeOfDescriptor(descriptor)

    override fun close() {
        val _ = close(descriptor)
    }
}

private fun stat.entryStatus(): EntryStatus = EntryStatus(toFileInfo(), key())

/** Where the system says the folder open as [descriptor] is, or null where it does not. */
internal expect fun placeOfDescriptor(descriptor: Int): Path?

internal actual fun foldersPastLimitOrNull(): FolderOpener? = null
