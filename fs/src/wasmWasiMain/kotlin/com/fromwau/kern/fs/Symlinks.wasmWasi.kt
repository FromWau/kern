@file:OptIn(UnsafeWasmMemoryApi::class, ExperimentalWasmInterop::class)

package com.fromwau.kern.fs

import com.fromwau.kern.host.Errno
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.fromSystemBytes
import com.fromwau.kern.text.InternalKernApi
import kotlin.wasm.ExperimentalWasmInterop
import kotlin.wasm.unsafe.UnsafeWasmMemoryApi
import kotlin.wasm.unsafe.withScopedMemoryAllocator

/**
 * A target such as `C:notes.txt` is stored as given on a POSIX host, while Windows stores it as absolute, read from that
 * drive's current folder, and wasmtime then refuses to read it back. WASI cannot tell its host, so such a link is read
 * back once made and, stored as another target, removed again and refused as [NameProblem.DriveRelative], as Windows
 * native refuses it.
 */
internal actual fun createLink(
    path: Path,
    target: Path,
): Exception? {
    failureOrNull { symlinkAt(path, target.toOsString()) }?.let { return it }
    if (!target.isDriveRelativeShaped() || readsBackAs(path, target)) return null
    deleteLink(path)?.let { return it }
    return LinkTargetRefused(FileError.InvalidName(target, NameProblem.DriveRelative))
}

private fun readsBackAs(
    link: Path,
    target: Path,
): Boolean = try {
    readLinkTarget(link) == target.toOsString()
} catch (_: OsCallFailure) {
    false
}

/**
 * Makes [path] a symlink holding [target] as it is, made from the folder it is named in: wasmtime on Windows looks a
 * relative target up from the folder it is handed, to pick a file or a folder link.
 */
internal fun symlinkAt(
    path: Path,
    target: OsString,
) {
    val at = path.wasiPath()
    val place = linkPlace(at.relative)
    val folder = place.folder?.let {
        openIn(WasiPath(at.fd, it), OpenFlag.DIRECTORY.bit, Right.FOLDER, fdflags = 0, follow = true, path = path)
    }
    try {
        withScopedMemoryAllocator { allocator ->
            val text = allocator.units(target)
            val name = allocator.units(place.name)
            wasiCall(path) { pathSymlink(text.address, text.length, folder ?: at.fd, name.address, name.length) }
        }
    } finally {
        folder?.let(::closeQuietly)
    }
}

/** Where a link at [relative] is made: the [folder] it is named in, null for the preopen itself, and its [name]. */
internal data class LinkPlace(val folder: OsString?, val name: OsString)

/** The [LinkPlace] of [relative], a path below a preopen, its last name kept with any trailing separator. */
internal fun linkPlace(relative: OsString): LinkPlace {
    val bytes = relative.encodedBytes()
    val nameEnd = bytes.indexOfLast { it != SLASH } + 1
    val nameStart = (nameEnd - 1 downTo 0).firstOrNull { bytes[it] == SLASH }?.plus(1)
        ?: return LinkPlace(null, relative)
    val folderEnd = (nameStart - 1 downTo 0).firstOrNull { bytes[it] != SLASH }?.plus(1)
        ?: return LinkPlace(null, relative)
    return LinkPlace(
        folder = OsString.fromSystemBytes(bytes.copyOfRange(0, folderEnd)),
        name = OsString.fromSystemBytes(bytes.copyOfRange(nameStart, bytes.size)),
    )
}

private const val SLASH = '/'.code.toByte()

// The lookup flags stay 0, as wasmtime refuses symlink_follow in path_link.
@InternalKernApi
public actual fun createHardLink(
    path: Path,
    target: Path,
): Exception? = failureOrNull {
    val source = target.wasiPath()
    val at = path.wasiPath()
    withScopedMemoryAllocator { allocator ->
        val oldName = allocator.units(source.relative)
        val newName = allocator.units(at.relative)
        wasiCall(path) {
            pathLink(
                oldFd = source.fd,
                oldLookupFlags = LookupFlag.following(false),
                oldPath = oldName.address,
                oldPathLength = oldName.length,
                newFd = at.fd,
                newPath = newName.address,
                newPathLength = newName.length,
            )
        }
    }
}

internal actual fun isSymlink(path: Path): Boolean = typeOrNull(path, followLinks = false) == FileType.Symlink

internal actual fun readLinkTarget(path: Path): OsString = readLinkWithin(path, LONGEST_LINK_BYTES)

/** [readLinkTarget], throwing `ENAMETOOLONG` for a target that does not fit in [maxBytes]. */
internal fun readLinkWithin(
    path: Path,
    maxBytes: Int,
): OsString {
    var size = minOf(FIRST_LINK_BUFFER_BYTES, maxBytes)
    while (true) {
        readLinkInto(path, size)?.let { return it }
        if (size >= maxBytes) throw wasiFailure(path, Errno.ENAMETOOLONG.wasi)
        size = minOf(size * 2, maxBytes)
    }
}

// Null when the target may not fit: Node answers ENOBUFS, and wasmtime fills the buffer, as preview1 lets it.
private fun readLinkInto(
    path: Path,
    size: Int,
): OsString? {
    val at = path.wasiPath()
    return withScopedMemoryAllocator { allocator ->
        val name = allocator.units(at.relative)
        val buffer = allocator.allocate(size)
        val used = allocator.allocate(Int.SIZE_BYTES)
        val errno = pathReadlink(at.fd, name.address, name.length, buffer.address.toInt(), size, used.address.toInt())
        when {
            errno == Errno.ENOBUFS.wasi -> null
            errno != SUCCESS -> throw wasiFailure(path, errno)
            used.loadInt() >= size -> null
            else -> OsString.fromSystemBytes(buffer.bytes(used.loadInt()))
        }
    }
}

private const val FIRST_LINK_BUFFER_BYTES = 256

// PATH_MAX, the buffer a POSIX readlink of kern reads into, so a target fits when it is at most 4095 bytes.
private const val LONGEST_LINK_BYTES = 4096

internal actual fun deleteLink(path: Path): Exception? =
    failureOrNull { path.callAt { fd, name, length -> pathUnlinkFile(fd, name, length) } }

internal actual fun moveLink(
    path: Path,
    target: Path,
): Exception? = failureOrNull { fileCalls.move(path, target) }

// Preview1 has no realpath, so each name is looked up without following and a link's text put in its place.
internal actual fun realPath(path: Path): Path = resolveReal(path, ::entryAt)

internal fun entryAt(path: Path): Entry {
    if (resolveIn(preopens, path) == null && leadsToAPreopen(preopens, path)) return Entry.Folder
    return when (statAt(path, follow = false).fileType()) {
        FileType.Directory -> Entry.Folder
        FileType.Symlink -> Entry.Link(readLinkTarget(path))
        else -> Entry.Other
    }
}

/** Whether [path] is a folder above one of [preopens], which is there though the host shows this program none of it. */
internal fun leadsToAPreopen(
    preopens: List<Preopen>,
    path: Path,
): Boolean {
    val names = path.components()
    return preopens.any { preopen ->
        val below = (Path("/") / preopen.prefix).components()
        below.size > names.size && below.subList(0, names.size) == names
    }
}

/** What a name is, as [resolveReal] needs it: a folder, a link holding [Link.target], or anything else. */
internal sealed interface Entry {
    data object Folder : Entry

    data class Link(val target: OsString) : Entry

    data object Other : Entry
}

/**
 * The absolute path [path] names with every link on the way resolved, each name looked up by [entryAt] from `/`: a
 * relative path and an absolute link target start there, a relative target at the link's folder. Throws `ELOOP` past
 * [LINKS_FOLLOWED] links, `ENOTDIR` for a name below one that is no folder, and what [entryAt] throws.
 */
internal fun resolveReal(
    path: Path,
    entryAt: (Path) -> Entry,
): Path {
    val names = ArrayDeque(path.toOsString().namesIn())
    val real = mutableListOf<OsString>()
    var links = 0
    var belowFile = false
    while (names.isNotEmpty()) {
        val name = names.removeFirst()
        if (belowFile) throw wasiFailure(real.asPath(), Errno.ENOTDIR.wasi)
        when (name) {
            CURRENT_DIR -> continue
            PARENT_DIR -> {
                real.removeLastOrNull()
                continue
            }
        }
        real += name
        when (val entry = entryAt(real.asPath())) {
            Entry.Folder -> Unit
            Entry.Other -> belowFile = true
            is Entry.Link -> {
                if (++links > LINKS_FOLLOWED) throw wasiFailure(path, Errno.ELOOP.wasi)
                if (entry.target.isEmpty()) throw wasiFailure(real.asPath(), Errno.ENOENT.wasi)
                real.removeLast()
                if (entry.target.startsWithText("/")) real.clear()
                names.addAll(0, entry.target.namesIn() + folderOnlyEnd(entry.target))
            }
        }
    }
    return real.asPath()
}

private fun OsString.namesIn(): List<OsString> = namesBetweenSlashes().filterNot { it.isEmpty() }

private fun List<OsString>.asPath(): Path = fold(Path("/")) { path, name -> path / name }

internal actual val systemTakesDotDotByName: Boolean = true

internal actual val linkAboveRootRefused: Boolean = false
