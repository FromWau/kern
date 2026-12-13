@file:OptIn(UnsafeWasmMemoryApi::class)

package com.fromwau.kern.fs

import com.fromwau.kern.host.Errno
import com.fromwau.kern.host.SystemCause
import kotlin.wasm.unsafe.UnsafeWasmMemoryApi
import kotlin.wasm.unsafe.withScopedMemoryAllocator
import kotlinx.io.RawSource
import kotlinx.io.files.Path

// Read before the gate, so it makes no preview1 call until one is used.
internal actual val fileCalls: FileCalls = object : FileCalls {
    override fun source(path: Path): RawSource = openFileSource(path)

    override fun list(folder: Path): Collection<Path> = folderEntries(folder).map { Path(folder, it) }

    override fun delete(
        path: Path,
        mustExist: Boolean,
    ) {
        try {
            removeEntry(path)
        } catch (e: OsCallFailure) {
            if (mustExist || e.ioCause != SystemCause.NotFound) throw e
        }
    }

    override fun move(
        from: Path,
        to: Path,
    ) {
        val source = from.wasiPath()
        val target = to.wasiPath()
        withScopedMemoryAllocator { allocator ->
            val oldName = allocator.utf8(source.relative)
            val newName = allocator.utf8(target.relative)
            wasiCall(from) {
                pathRename(source.fd, oldName.address, oldName.length, target.fd, newName.address, newName.length)
            }
        }
    }
}

/** Removes the file, link or empty folder at [path], a link as itself; throws why it could not. */
internal fun removeEntry(path: Path) {
    if (statAt(path, follow = false).fileType() == FileType.Directory) {
        path.callAt { fd, name, length -> pathRemoveDirectory(fd, name, length) }
    } else {
        path.callAt { fd, name, length -> pathUnlinkFile(fd, name, length) }
    }
}

/** The names in [folder], `.` and `..` left out. */
private fun folderEntries(folder: Path): List<String> {
    val fd = openAt(folder, OpenFlag.DIRECTORY.bit, Right.FOLDER, fdflags = 0, follow = true)
    val names = try {
        readNames(fd, folder)
    } catch (e: Throwable) {
        // The listing's failure is the one worth reporting, so a close that also fails is not.
        fdClose(fd)
        throw e
    }
    closeFd(fd, folder)
    return names
}

// Whole and partial entries fill the buffer, so a read that fills it all is asked again from the last whole entry.
private fun readNames(
    fd: Int,
    folder: Path,
): List<String> = withScopedMemoryAllocator { allocator ->
    val buffer = allocator.allocate(READDIR_BUFFER_BYTES)
    val used = allocator.allocate(Int.SIZE_BYTES)
    val names = mutableListOf<String>()
    var cookie = 0L
    var more = true
    while (more) {
        wasiCall(folder) { fdReaddir(fd, buffer.address.toInt(), READDIR_BUFFER_BYTES, cookie, used.address.toInt()) }
        val filled = used.loadInt()
        var offset = 0
        var progressed = false
        while (offset + DIRENT_SIZE <= filled) {
            val entry = (buffer + offset).dirent()
            val end = offset + DIRENT_SIZE + entry.nameLength
            if (end > filled) break
            val name = (buffer + offset + DIRENT_SIZE).bytes(entry.nameLength).decodeToString()
            if (!name.isDotName()) names += name
            cookie = entry.next
            offset = end
            progressed = true
        }
        more = filled == READDIR_BUFFER_BYTES
        // A name longer than the whole buffer cannot be read, and asking again would never end.
        if (more && !progressed) throw wasiFailure(folder, Errno.EINVAL.wasi)
    }
    names
}

private const val READDIR_BUFFER_BYTES = 4096

// The removal is tried again where the failure is typed by its errno, which kotlinx-io's exception is not.
internal actual fun whyNotDeleted(
    path: Path,
    failure: Exception,
): Exception? = try {
    removeEntry(path)
    null
} catch (e: OsCallFailure) {
    e
}

// Preview1 has no mode for a new folder, so [mode] is not used.
internal actual fun createFolder(
    path: Path,
    mode: Int,
): FolderMade = try {
    path.callAt { fd, name, length -> pathCreateDirectory(fd, name, length) }
    FolderMade.Made
} catch (e: OsCallFailure) {
    FolderMade.Refused(e)
}
