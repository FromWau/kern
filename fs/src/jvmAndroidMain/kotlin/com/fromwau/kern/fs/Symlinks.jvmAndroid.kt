package com.fromwau.kern.fs

import com.fromwau.kern.text.InternalKernApi
import kotlinx.io.files.Path
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption

// A name java.nio cannot parse, as Windows refuses one holding `<` or `?`, can be no link.
internal actual fun isSymlink(path: Path): Boolean = try {
    Files.isSymbolicLink(path.toNio())
} catch (_: InvalidPathException) {
    false
}

// A path java.nio reads from the link keeps a trailing slash, which one it parses from a string drops.
internal actual fun readLinkText(path: Path): String = Files.readSymbolicLink(path.toNio()).toString()

internal actual fun deleteLink(path: Path): Exception? = try {
    Files.delete(path.toNio())
    null
} catch (e: Exception) {
    e
}

internal actual fun moveLink(
    path: Path,
    target: Path,
): Exception? = try {
    Files.move(
        path.toNio(),
        target.toNio(),
        LinkOption.NOFOLLOW_LINKS,
        StandardCopyOption.ATOMIC_MOVE,
    )
    null
} catch (e: Exception) {
    e
}

internal actual fun createLink(
    path: Path,
    target: Path,
): Exception? = try {
    Files.createSymbolicLink(path.toNio(), target.toNio())
    null
} catch (e: Exception) {
    e
}

@InternalKernApi
public actual fun createHardLink(
    path: Path,
    target: Path,
): Exception? = try {
    Files.createLink(path.toNio(), target.toNio())
    null
} catch (e: Exception) {
    e
}

// java.nio follows links on every platform, Windows included, where kotlinx-io's resolve may not.
internal actual fun realPath(path: Path): Path = Path(path.toNio().toRealPath().toString())

@InternalKernApi
public actual fun Path.systemName(): String = toString()
