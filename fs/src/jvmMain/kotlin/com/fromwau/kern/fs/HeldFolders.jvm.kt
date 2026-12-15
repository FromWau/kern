package com.fromwau.kern.fs

import com.fromwau.kern.ffm.AT_FDCWD
import com.fromwau.kern.ffm.OpenFlag
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.encodedBytes
import java.io.IOException
import java.nio.file.AccessDeniedException
import java.nio.file.DirectoryStream
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.NotDirectoryException
import java.nio.file.SecureDirectoryStream
import java.nio.file.attribute.BasicFileAttributeView
import java.nio.file.Path as JavaPath

internal actual fun holdFolder(path: Path): HeldFolder {
    val calls = FfmFiles.here ?: return holdFolderByPath(path)
    return openHeld(calls, AT_FDCWD, path.encodedBytes(), path)
}

/** The folder [name] in the folder open as [folder], at [path], held open; [LevelMoved] when no folder is there. */
private fun openHeld(
    calls: FfmFiles,
    folder: Int,
    name: ByteArray,
    path: Path,
): HeldFolder = when (val opened = calls.openAt(folder, name, FOLDER_OPEN)) {
    is Opened.Fd -> FdHeldFolder(calls, opened.fd, path)
    is Opened.Failed -> {
        throw if (opened.errno.meansFolderMoved()) LevelMoved(path) else calls.failure(opened.errno, path)
    }
}

/** A [HeldFolder] open as [fd], at [path], each name read and removed relative to it. */
private class FdHeldFolder(
    private val calls: FfmFiles,
    private val fd: Int,
    private val path: Path,
) : HeldFolder {
    override fun list(): List<OsString> {
        // A read moves its descriptor's offset, so each listing reads one of its own from the start.
        val flags = OpenFlag.RDONLY.bit or OpenFlag.CLOEXEC.bit
        val own = when (val opened = calls.openAt(fd, CURRENT_DIR.encodedBytes(), flags)) {
            is Opened.Fd -> opened.fd
            is Opened.Failed -> throw calls.failure(opened.errno, path)
        }
        val stream = calls.folderStreamOf(own)
        try {
            return calls.readNames(stream, path)
        } finally {
            calls.closeFolderStream(stream)
        }
    }

    override fun child(name: OsString): HeldFolder = openHeld(calls, fd, name.encodedBytes(), path / name)

    override fun remove(
        name: OsString,
        folder: Boolean,
    ) = calls.removeAt(fd, name.encodedBytes(), folder, about = path / name)

    override fun close() {
        calls.close(fd)
    }
}

internal actual fun pinFolder(path: Path): FolderPin {
    val calls = FfmFiles.here ?: return pinByStream(path)
    return when (val opened = calls.openAt(AT_FDCWD, path.encodedBytes(), PIN_OPEN)) {
        is Opened.Fd -> {
            val key = try {
                calls.keyOf(opened.fd, path)
            } catch (e: Exception) {
                calls.close(opened.fd)
                throw e
            }
            FolderPin(key) { calls.close(opened.fd) }
        }
        is Opened.Failed -> {
            throw if (opened.errno.meansFolderMoved()) LevelMoved(path) else calls.failure(opened.errno, path)
        }
    }
}

/**
 * The folder at [path] held as an open listing, the JVM's only way without FFM, which follows a link at its last name;
 * nothing is held in a folder this process may not list, which the writer then reaches by path alone.
 *
 * A listing gives no device and inode, only the JDK's own file key, so the check that the folder held is the one at
 * [path] compares that key with the one the JDK reads for [path], and the pin's [FolderPin.key] is the one [path] has
 * in the same read.
 */
internal fun pinByStream(path: Path): FolderPin = try {
    val stream = Files.newDirectoryStream(path.toNio())
    val key = try {
        keyOf(stream, path)
    } catch (e: Exception) {
        stream.closeQuietly()
        throw e
    }
    FolderPin(key) { stream.closeQuietly() }
} catch (_: AccessDeniedException) {
    FolderPin(key = null) {}
} catch (_: NoSuchFileException) {
    throw LevelMoved(path)
} catch (_: NotDirectoryException) {
    throw LevelMoved(path)
}

/**
 * The key of the folder [stream] lists, which is at [path]; [LevelMoved] when another folder is there by now. Null
 * where the JDK cannot key the stream itself, as without a [SecureDirectoryStream], or cannot key files at all.
 */
private fun keyOf(
    stream: DirectoryStream<JavaPath>,
    path: Path,
): FileKey? {
    if (!hasUnixView) return null
    val held = (stream as? SecureDirectoryStream<JavaPath>)
        ?.getFileAttributeView(BasicFileAttributeView::class.java)
        ?.readAttributes()
        ?.fileKey()
        ?: return null
    val there = Files.readAttributes(path.toNio(), "unix:dev,ino,fileKey")
    if (there["fileKey"] != held) throw LevelMoved(path)
    return there.fileKey()
}

private fun DirectoryStream<JavaPath>.closeQuietly() {
    try {
        close()
    } catch (_: IOException) {
    }
}
