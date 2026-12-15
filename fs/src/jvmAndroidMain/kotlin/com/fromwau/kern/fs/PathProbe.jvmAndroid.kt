package com.fromwau.kern.fs

import com.fromwau.kern.env.workingDirectory
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.toJavaPathOrNull
import com.fromwau.kern.result.getOrNull
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.NoSuchFileException
import java.nio.file.Paths
import java.nio.file.attribute.BasicFileAttributes

/**
 * This path as java.nio names it, a relative one taken from the working directory first: java.nio resolves it against
 * `user.dir`, decoded text that loses each byte the JDK's charset cannot spell.
 */
internal fun Path.toNio(): java.nio.file.Path = resolvedFromWorkingDirectory(toNioAsGiven())

/** This path as java.nio names it, a relative one kept relative, as a link stores its target. */
internal fun Path.toNioAsGiven(): java.nio.file.Path =
    // Null for a NUL, or a name nio refuses on Windows.
    toJavaPathOrNull() ?: throw InvalidPathException(toString(), "no java.nio path")

// The kernel follows this link straight to the working directory, its bytes and the folders above it never read.
private val systemWorkingDirectory: java.nio.file.Path? by lazy {
    Paths.get("/proc/self/cwd").takeIf { Files.isDirectory(Paths.get("/proc/self")) }
}

// Without /proc, as on macOS, from the working directory's path; left relative where even that cannot be had.
private fun resolvedFromWorkingDirectory(path: java.nio.file.Path): java.nio.file.Path {
    if (path.isAbsolute || path.toString().isEmpty()) return path
    systemWorkingDirectory?.let { return it.resolve(path) }
    val folder = workingDirectory().getOrNull()?.toJavaPathOrNull() ?: return path
    return folder.resolve(path)
}

/** [probePath] through java.nio, for a runtime fs cannot call libc on. */
internal fun probePathByNio(path: Path): PathProbe = try {
    val attributes = Files.readAttributes(path.toNio(), BasicFileAttributes::class.java)
    presentProbe(attributes.fileType(), attributes.size())
} catch (e: Exception) {
    e.asProbe()
}

// java.nio names no FIFO or device, which typeOf then asks the platform about.
private fun BasicFileAttributes.fileType(): FileType = when {
    isRegularFile -> FileType.Regular
    isDirectory -> FileType.Directory
    else -> FileType.Other
}

/** What a failed lookup means: [PathProbe.Absent] when the path cannot resolve, [PathProbe.Denied] otherwise. */
internal fun Exception.asProbe(): PathProbe = when (this) {
    // Nothing is at a missing name, and nothing can be at one the platform refuses to parse at all.
    is NoSuchFileException, is InvalidPathException -> PathProbe.Absent
    is FileSystemException -> if (runsThroughFile()) PathProbe.Absent else PathProbe.Denied(this)
    else -> PathProbe.Denied(this)
}

// A path running through a file is absent, as ENOTDIR is natively. JDK 25 raises it as NoSuchFileException, but JDK
// 22 as a bare FileSystemException with only the system's message, so the nearest existing ancestor is asked instead.
private fun FileSystemException.runsThroughFile(): Boolean {
    var ancestor = file?.let { Path(it).folderOrNull() }
    while (ancestor != null) {
        val found = try {
            Files.readAttributes(ancestor.toNio(), BasicFileAttributes::class.java)
        } catch (_: Exception) {
            null
        }
        if (found != null) return !found.isDirectory
        ancestor = ancestor.folderOrNull()
    }
    return false
}
