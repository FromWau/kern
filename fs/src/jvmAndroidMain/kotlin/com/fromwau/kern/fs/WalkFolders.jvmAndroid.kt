package com.fromwau.kern.fs

import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.text.utf8Size
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.NotDirectoryException
import java.nio.file.Paths
import java.nio.file.SecureDirectoryStream
import java.nio.file.attribute.BasicFileAttributeView
import kotlin.time.Instant
import kotlinx.io.files.Path
import java.nio.file.Path as JavaPath

/**
 * Opens [real] in its parent with no link followed at its name, where the runtime hands out a [SecureDirectoryStream];
 * elsewhere, as on a runtime without one, the walk looks the entries up by path.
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
            WalkHold.Held(StreamWalkFolder(opened as SecureDirectoryStream<JavaPath>))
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
 * Those cannot tell a FIFO, device or socket apart, so such an entry is looked up by its path instead.
 */
private class StreamWalkFolder(
    private val stream: SecureDirectoryStream<JavaPath>,
) : WalkFolder {
    override fun ownInfo(entry: Path): Result<FileInfo, FileError.LookupError> {
        // Looked up by its full path, so an entry the system cannot name by path fails at its lookup as it always did.
        if (entry.toString().utf8Size() >= PATH_MAX_BYTES) return SystemLookups.ownInfo(entry)
        entry.refusedPath()?.let { return it }
        val attributes = try {
            stream
                .getFileAttributeView(Paths.get(entry.name), BasicView, LinkOption.NOFOLLOW_LINKS)
                .readAttributes()
        } catch (_: NoSuchFileException) {
            return Err(FileError.NotFound(entry))
        } catch (e: Exception) {
            return entry.inaccessibleUnlessGone(e)
        }
        val type = when {
            attributes.isSymbolicLink -> FileType.Symlink
            attributes.isDirectory -> FileType.Directory
            attributes.isRegularFile -> FileType.Regular
            else -> return SystemLookups.ownInfo(entry)
        }
        val modified = attributes.lastModifiedTime().toInstant()
        return Ok(
            FileInfo(
                type = type,
                size = attributes.size(),
                modifiedAt = Instant.fromEpochSeconds(modified.epochSecond, modified.nano),
                changedAt = null,
                permissions = null,
                ownedByMe = null,
                links = null,
            ),
        )
    }

    override fun close() {
        stream.close()
    }
}

private val BasicView = BasicFileAttributeView::class.java

// Linux's limit on a path handed to the system; a folder is held only where the JDK runs on Linux.
private const val PATH_MAX_BYTES = 4096
