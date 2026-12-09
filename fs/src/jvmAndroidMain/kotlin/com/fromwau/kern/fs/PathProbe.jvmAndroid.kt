package com.fromwau.kern.fs

import kotlinx.io.files.FileMetadata
import kotlinx.io.files.Path
import kotlinx.io.files.SystemPathSeparator
import java.nio.charset.Charset
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.NoSuchFileException
import java.nio.file.Paths
import java.nio.file.attribute.BasicFileAttributes

// kotlinx-io keeps its File internal, so the way to java.nio is the string; Paths.get, as Android has it from API 26.
/** This path as java.nio sees it. */
internal fun Path.toNio(): java.nio.file.Path = Paths.get(toString())

// java.io.File, which kotlinx-io looks through here, answers false for a refused lookup exactly as it does for a
// missing file, while java.nio tells them apart by exception.
/** [probePath] through java.nio, for a runtime fs cannot call libc on. */
internal fun probePathByNio(path: Path): PathProbe = try {
    val attributes = Files.readAttributes(path.toNio(), BasicFileAttributes::class.java)
    PathProbe.Present(
        FileMetadata(
            isRegularFile = attributes.isRegularFile,
            isDirectory = attributes.isDirectory,
            size = if (attributes.isRegularFile) attributes.size() else -1L,
        ),
    )
} catch (e: Exception) {
    e.asProbe()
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
    var ancestor = file?.let { Paths.get(it).parent }
    while (ancestor != null) {
        if (Files.exists(ancestor)) return !Files.isDirectory(ancestor)
        ancestor = ancestor.parent
    }
    return false
}

internal actual val kotlinxFollowsLinks: Boolean = true

// Only the encoder decides: Windows' Paths.get also refuses `?` or `*`, names it spells but will not take.
internal actual fun String.isUnencodablePath(): Boolean = fileNameEncoding?.newEncoder()?.canEncode(this) == false

// The locale's encoding on Unix, ASCII under LANG=C; none on Windows, whose UTF-16 spells all. Android names in UTF-8.
internal val fileNameEncoding: Charset? by lazy {
    if (SystemPathSeparator == '\\') return@lazy null
    val name = System.getProperty("sun.jnu.encoding") ?: return@lazy Charsets.UTF_8
    try {
        Charset.forName(name)
    } catch (_: IllegalArgumentException) {
        Charsets.UTF_8
    }
}
