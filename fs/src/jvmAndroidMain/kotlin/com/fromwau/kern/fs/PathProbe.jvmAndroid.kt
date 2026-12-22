package com.fromwau.kern.fs

import com.fromwau.kern.env.workingDirectory
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.Flavour
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.hostFlavour
import com.fromwau.kern.path.toJavaPathOrNull
import com.fromwau.kern.result.getOrNull
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.LinkOption
import java.nio.file.Paths
import java.nio.file.attribute.BasicFileAttributes

/**
 * This path as java.nio names it, a relative one taken from the working directory first: java.nio resolves it against
 * `user.dir`, decoded text that loses each byte the JDK's charset cannot spell.
 */
internal fun Path.toNio(): java.nio.file.Path = resolvedFromWorkingDirectory(toNioAsGiven())

/**
 * [toNio] for a call on what is at this path, or on a file it makes when [makesFile]. java.nio drops a trailing
 * separator, which names a folder, so for a path ending in one this throws what the system answers instead: NotFound,
 * as for `ENOTDIR`, where no folder of its own is there, a link to one included, and, where [makesFile], what an open
 * that creates answers for such a name whatever is there.
 */
internal fun Path.toNioAsNamed(makesFile: Boolean = false): java.nio.file.Path {
    val nio = toNio()
    if (!hasTrailingSeparator) return nio
    if (makesFile) throw OsCallFailure(namedFolderMadeAsFile, this, "Is a directory")
    if (!Files.isDirectory(nio, LinkOption.NOFOLLOW_LINKS)) {
        throw OsCallFailure(SystemCause.NotFound, this, "Not a directory")
    }
    return nio
}

// open(2) answers EISDIR for O_CREAT on such a name; Windows refuses it as an invalid name, which windowsCause reads.
private val namedFolderMadeAsFile: SystemCause =
    if (hostFlavour == Flavour.Windows) SystemCause.NotFound else SystemCause.IsADirectory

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
    val attributes = nioCall(path, followLast = true) {
        Files.readAttributes(path.toNio(), BasicFileAttributes::class.java)
    }
    val type = attributes.fileType()
    // java.nio drops a trailing slash, which only a folder answers: stat(2) refuses anything else with ENOTDIR.
    if (path.hasTrailingSeparator && type != FileType.Directory) return PathProbe.Absent
    presentProbe(type, attributes.size())
} catch (e: Exception) {
    e.asProbe()
}

/** What a failed lookup means: [PathProbe.Absent] when the path cannot resolve, [PathProbe.Denied] otherwise. */
internal fun Exception.asProbe(): PathProbe =
    // Nothing is at a missing name, and nothing can be at one the platform refuses to parse at all.
    if (this is InvalidPathException || ioCause() == SystemCause.NotFound) PathProbe.Absent else PathProbe.Denied(this)

// java.nio names no FIFO or device, which typeOf then asks the platform about.
private fun BasicFileAttributes.fileType(): FileType = when {
    isRegularFile -> FileType.Regular
    isDirectory -> FileType.Directory
    else -> FileType.Other
}
