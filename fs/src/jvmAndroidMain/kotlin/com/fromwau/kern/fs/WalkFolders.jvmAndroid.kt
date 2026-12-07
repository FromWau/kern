package com.fromwau.kern.fs

import com.fromwau.kern.result.Result
import com.fromwau.kern.result.getOrNull
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.NotDirectoryException
import java.nio.file.Paths
import java.nio.file.SecureDirectoryStream
import java.nio.file.attribute.BasicFileAttributeView
import java.nio.file.attribute.BasicFileAttributes
import kotlin.time.Instant
import kotlinx.io.files.Path
import java.nio.file.Path as JavaPath

/**
 * Opens [real] in its parent with no link followed at its name, where the runtime hands out a [SecureDirectoryStream];
 * without one, the walk looks the entries up by path.
 */
internal actual fun openWalkFolder(real: Path): WalkHold {
    val parent = real.parent ?: return WalkHold.ByPath
    val above = try {
        Files.newDirectoryStream(Paths.get(parent.toString()))
    } catch (_: Exception) {
        return WalkHold.ByPath
    }
    return above.use { stream ->
        if (stream !is SecureDirectoryStream<JavaPath>) return WalkHold.ByPath
        try {
            val opened = stream.newDirectoryStream(Paths.get(real.name), LinkOption.NOFOLLOW_LINKS)
            WalkHold.Held(StreamWalkFolder(opened))
        } catch (e: FileSystemException) {
            // A link at the name answers ELOOP, which the JDK reports with this reason rather than a type of its own.
            val linkThere = e.reason?.contains("symbolic link") == true
            if (e is NoSuchFileException || e is NotDirectoryException || linkThere) WalkHold.Moved else WalkHold.ByPath
        } catch (_: Exception) {
            WalkHold.ByPath
        }
    }
}

/**
 * A [WalkFolder] on a [SecureDirectoryStream], which reads an entry's basic attributes relative to the open folder.
 * Those cannot tell a FIFO, device or socket apart, so such an entry's kind is looked up by its path, and is
 * [FileType.Other] where that path no longer leads to one.
 */
private class StreamWalkFolder(
    private val stream: SecureDirectoryStream<JavaPath>,
) : WalkFolder {
    override fun ownInfo(entry: Path): Result<FileInfo, FileError.LookupError> = entry.ownInfoInHeld { name ->
        stream
            .getFileAttributeView(Paths.get(name), BasicView, LinkOption.NOFOLLOW_LINKS)
            .readAttributes()
            .infoOf(entry)
    }

    override fun close() {
        stream.close()
    }
}

/** These attributes of [entry] as its [FileInfo], a kind they cannot tell apart looked up by its path. */
private fun BasicFileAttributes.infoOf(entry: Path): FileInfo {
    val type = when {
        isSymbolicLink -> FileType.Symlink
        isDirectory -> FileType.Directory
        isRegularFile -> FileType.Regular
        else -> SystemLookups.ownInfo(entry).getOrNull()?.type?.takeIf { it in SPECIAL_TYPES } ?: FileType.Other
    }
    val modified = lastModifiedTime().toInstant()
    return FileInfo(
        type = type,
        size = size(),
        modifiedAt = Instant.fromEpochSeconds(modified.epochSecond, modified.nano),
        changedAt = null,
        permissions = null,
        ownedByMe = null,
        links = null,
    )
}

private val BasicView = BasicFileAttributeView::class.java

private val SPECIAL_TYPES = setOf(FileType.Fifo, FileType.CharacterDevice, FileType.BlockDevice, FileType.Socket)
