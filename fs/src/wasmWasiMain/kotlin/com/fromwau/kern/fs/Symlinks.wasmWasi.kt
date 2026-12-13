@file:OptIn(UnsafeWasmMemoryApi::class)

package com.fromwau.kern.fs

import com.fromwau.kern.host.Errno
import com.fromwau.kern.text.InternalKernApi
import kotlin.wasm.unsafe.UnsafeWasmMemoryApi
import kotlin.wasm.unsafe.withScopedMemoryAllocator
import kotlinx.io.files.Path

internal actual fun createLink(
    path: Path,
    target: Path,
): Exception? = failureOf {
    val at = path.wasiPath()
    withScopedMemoryAllocator { allocator ->
        val text = allocator.utf8(target.toString())
        val name = allocator.utf8(at.relative)
        wasiCall(path) { pathSymlink(text.address, text.length, at.fd, name.address, name.length) }
    }
}

// The lookup flags stay 0, as wasmtime refuses symlink_follow in path_link.
@InternalKernApi
public actual fun createHardLink(
    path: Path,
    target: Path,
): Exception? = failureOf {
    val source = target.wasiPath()
    val at = path.wasiPath()
    withScopedMemoryAllocator { allocator ->
        val oldName = allocator.utf8(source.relative)
        val newName = allocator.utf8(at.relative)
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

internal actual fun readLinkText(path: Path): String = readLinkText(path, LONGEST_LINK_BYTES)

/** [readLinkText], throwing `ENAMETOOLONG` for a target that does not fit in [maxBytes]. */
internal fun readLinkText(
    path: Path,
    maxBytes: Int,
): String {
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
): String? {
    val at = path.wasiPath()
    return withScopedMemoryAllocator { allocator ->
        val name = allocator.utf8(at.relative)
        val buffer = allocator.allocate(size)
        val used = allocator.allocate(Int.SIZE_BYTES)
        val errno = pathReadlink(at.fd, name.address, name.length, buffer.address.toInt(), size, used.address.toInt())
        when {
            errno == Errno.ENOBUFS.wasi -> null
            errno != SUCCESS -> throw wasiFailure(path, errno)
            used.loadInt() >= size -> null
            else -> buffer.bytes(used.loadInt()).decodeToString()
        }
    }
}

private const val FIRST_LINK_BUFFER_BYTES = 256

// PATH_MAX, the buffer a POSIX readlink of kern reads into, so a target fits when it is at most 4095 bytes.
private const val LONGEST_LINK_BYTES = 4096

internal actual fun deleteLink(path: Path): Exception? =
    failureOf { path.callAt { fd, name, length -> pathUnlinkFile(fd, name, length) } }

internal actual fun moveLink(
    path: Path,
    target: Path,
): Exception? = failureOf { fileCalls.move(path, target) }

// Preview1 has no realpath, so each name is looked up without following and a link's text put in its place.
internal actual fun realPath(path: Path): Path = resolveReal(path, ::entryAt)

private fun entryAt(path: Path): Entry {
    if (resolveIn(preopens, path) == null && path.leadsToAPreopen()) return Entry.Folder
    return when (statAt(path, follow = false).fileType()) {
        FileType.Directory -> Entry.Folder
        FileType.Symlink -> Entry.Link(readLinkText(path))
        else -> Entry.Other
    }
}

// A folder above a preopen, such as `/` above `/tmp`, is no file the host lets this program see, but it is there.
private fun Path.leadsToAPreopen(): Boolean {
    val names = toString().trim('/')
    return preopens.any { it.prefix.trimEnd('/').startsWith("$names/") }
}

/** What a name is, as [resolveReal] needs it: a folder, a link holding [Link.text], or anything else. */
internal sealed interface Entry {
    data object Folder : Entry

    data class Link(val text: String) : Entry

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
    val names = ArrayDeque(path.toString().namesIn())
    val real = mutableListOf<String>()
    var links = 0
    var belowFile = false
    while (names.isNotEmpty()) {
        val name = names.removeFirst()
        if (belowFile) throw wasiFailure(real.asPath(), Errno.ENOTDIR.wasi)
        when (name) {
            "." -> continue
            ".." -> {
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
                if (entry.text.isEmpty()) throw wasiFailure(real.asPath(), Errno.ENOENT.wasi)
                real.removeLast()
                if (entry.text.startsWith('/')) real.clear()
                names.addAll(0, entry.text.namesIn() + folderOnlyEnd(entry.text))
            }
        }
    }
    return real.asPath()
}

private fun String.namesIn(): List<String> = split('/').filter { it.isNotEmpty() }

private fun List<String>.asPath(): Path = Path("/${joinToString("/")}")

/** The [OsCallFailure] [call] threw, or null when it passed. */
private inline fun failureOf(call: () -> Unit): Exception? = try {
    call()
    null
} catch (e: OsCallFailure) {
    e
}

@InternalKernApi
public actual fun Path.systemName(): String = toString()
