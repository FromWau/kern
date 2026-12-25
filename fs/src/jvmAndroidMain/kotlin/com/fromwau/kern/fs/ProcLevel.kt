package com.fromwau.kern.fs

import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.entry
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import java.nio.file.AccessDeniedException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.DirectoryNotEmptyException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.FileSystemException
import java.nio.file.FileSystemLoopException
import java.nio.file.NoSuchFileException
import java.nio.file.NotDirectoryException
import java.nio.file.NotLinkException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Instant
import kotlinx.io.Buffer

/** A folder or a file held open as the descriptor [number] until closed. */
internal class HeldDescriptor(
    val number: Int,
    private val release: () -> Unit,
) : AutoCloseable {
    /** Its link in `/proc/self/fd`, which the kernel resolves to what is held, wherever that is by now. */
    val link: Path = Path("$PROC_DESCRIPTORS/$number")

    private val closed = AtomicBoolean(false)

    // Once only: by a second time the number can be another file's.
    override fun close() {
        if (closed.compareAndSet(false, true)) release()
    }
}

/**
 * Holds the folder at [at] open, never through a link at its last name, needing no read permission. Throws [LevelMoved]
 * when no folder is there, or why it could not be opened, each naming [about].
 */
internal expect fun holdDescriptor(
    at: Path,
    about: Path,
): HeldDescriptor

/**
 * A [Level] held open as [held], each name reached through [HeldDescriptor.link], since java.nio takes no name in an
 * open folder. A failure names the entry below [path], as the caller knows it.
 */
internal class ProcLevel(
    private val held: HeldDescriptor,
    override val path: Path,
) : Level {
    private val inside = PathLevel(held.link)

    override fun pathOf(name: OsString): Path = path.entry(name)

    private fun linkTo(name: OsString): Path = held.link.entry(name)

    /** Runs [call], its failure naming what it met below [path] rather than below the link. */
    private inline fun <T> named(call: () -> T): T = try {
        call()
    } catch (e: Exception) {
        throw e.renamed(from = held.link, to = path)
    }

    override fun openSource(
        name: OsString,
        streams: Boolean,
    ): FileSource {
        if (name.toStringOrNull() != null) return SourceIn(named { inside.openSource(name, streams) })
        // Android reads the info of an open file whose name is not text by its path, so the link has to stay.
        val kept = holdDescriptor(linkTo(CURRENT_DIR), about = path)
        val again = ProcLevel(kept, path)
        return try {
            again.SourceIn(again.named { again.inside.openSource(name, streams) }, kept)
        } catch (e: Exception) {
            kept.close()
            throw e
        }
    }

    override fun openSink(
        name: OsString,
        append: Boolean,
        permissions: Int?,
        newMode: Int,
    ): FileSink = SinkIn(named { inside.openSink(name, append, permissions, newMode) })

    override fun checkWritable(name: OsString) = named { inside.checkWritable(name) }

    override fun createHeldFile(
        name: OsString,
        permissions: Int?,
        newMode: Int,
    ): HeldFile = FileIn(named { inside.createHeldFile(name, permissions, newMode) })

    override fun permissionBits(name: OsString): Int? = named { inside.permissionBits(name) }

    override fun copyGroup(
        from: OsString,
        to: OsString,
    ): Boolean = named { inside.copyGroup(from, to) }

    override fun backUp(
        from: OsString,
        to: OsString,
        ownerOnly: Boolean,
    ): HeldFile = copyFile(from, to, ownerOnly)

    override fun rename(
        from: OsString,
        to: OsString,
    ) = named { inside.rename(from, to) }

    override fun delete(name: OsString) = named { inside.delete(name) }

    override fun isGone(name: OsString): Boolean = inside.isGone(name)

    override fun list(): List<OsString> = named { inside.list() }

    override fun sync(): Exception? = inside.sync()?.renamed(from = held.link, to = path)

    override fun info(): FileInfo = named { inside.info() }

    override fun key(): FileKey? = inside.key()

    override fun typeOf(name: OsString): FileType? = named { inside.typeOf(name) }

    override fun infoOf(name: OsString): FileInfo = named { inside.infoOf(name) }

    override fun child(name: OsString): Level {
        val folder = pathOf(name)
        return ProcLevel(holdDescriptor(linkTo(name), about = folder), folder)
    }

    override fun makeFolder(
        name: OsString,
        mode: Int,
    ): Boolean = named { inside.makeFolder(name, mode) }

    override fun readLinkTarget(name: OsString): OsString = named { inside.readLinkTarget(name) }

    override fun createLink(
        name: OsString,
        target: Path,
    ) = named { inside.createLink(name, target) }

    override fun remove(
        name: OsString,
        folder: Boolean,
    ) = named { inside.remove(name, folder) }

    override fun move(
        from: OsString,
        to: Level,
        toName: OsString,
    ) {
        to as ProcLevel
        named { to.named { inside.move(from, to.inside, toName) } }
    }

    override fun renameNoReplace(
        from: OsString,
        to: OsString,
    ): NoReplaceRename = when (val renamed = inside.renameNoReplace(from, to)) {
        is NoReplaceRename.Failed -> NoReplaceRename.Failed(renamed.failure.renamed(from = held.link, to = path))
        else -> renamed
    }

    override fun openAppend(
        name: OsString,
        permissions: Int?,
        newMode: Int,
    ): Result<AppendFile, FileError> = try {
        Ok(named { openAppendChannel(linkTo(name), pathOf(name), followLinks = false, permissions, newMode) })
    } catch (e: Exception) {
        Err(writeFailed(pathOf(name), e))
    }

    override fun tryLock(
        name: OsString,
        permissions: Int?,
        newMode: Int,
    ): OsLock = when (val lock = tryOsLock(linkTo(name), permissions, newMode, followLinks = false)) {
        is OsLock.Held -> OsLock.Held(
            lock.key,
            lock.deleted,
            keyNow = { fileKeyOrNull(linkTo(name), followLinks = false) },
            lock.release,
        )
        else -> lock.renamed(from = held.link, to = path)
    }

    override fun close() = held.close()

    /** [source], its failures naming the file below [path], with [kept] held open until it is closed. */
    private inner class SourceIn(
        private val source: FileSource,
        private val kept: HeldDescriptor? = null,
    ) : FileSource {
        private var closed = false

        override fun info(): FileInfo = named { source.info() }

        override fun readAtMostTo(
            sink: Buffer,
            byteCount: Long,
        ): Long = named { source.readAtMostTo(sink, byteCount) }

        override fun close() {
            if (closed) return
            closed = true
            try {
                named { source.close() }
            } finally {
                kept?.close()
            }
        }
    }

    /** [sink], its failures naming the file below [path]. */
    private inner class SinkIn(private val sink: FileSink) : FileSink by sink {
        override fun setModifiedTime(time: Instant) = named { sink.setModifiedTime(time) }

        override fun permissionBits(): Int? = named { sink.permissionBits() }

        override fun setPermissions(bits: Int) = named { sink.setPermissions(bits) }

        override fun info(): FileInfo = named { sink.info() }
    }

    /** [file], renamed within the folder held open, its failures naming it below [path]. */
    private inner class FileIn(private val file: HeldFile) : HeldFile by file {
        override fun setPermissions(bits: Int) = named { file.setPermissions(bits) }

        override fun permissionBits(): Int? = named { file.permissionBits() }

        override fun setModifiedTime(time: Instant) = named { file.setModifiedTime(time) }

        override fun moveTo(target: Path) = named { file.moveTo(linkTo(target.nameOrEmpty())) }

        override fun keepForReading() = named { file.keepForReading() }

        override fun info(): FileInfo = named { file.info() }
    }
}

/** This failure as the same one met below [to], where it names a path below [from]. */
internal fun Exception.renamed(
    from: Path,
    to: Path,
): Exception {
    val renamed = when (this) {
        is OsCallFailure -> {
            val inner = cause.let { if (it is Exception) it.renamed(from, to) else it }
            OsCallFailure(ioCause, path.movedTo(from, to), words, errno, inner)
        }
        is FileSystemException -> renamed(from, to)
        else -> return this
    }
    renamed.stackTrace = stackTrace
    suppressed.forEach(renamed::addSuppressed)
    return renamed
}

private fun FileSystemException.renamed(
    from: Path,
    to: Path,
): FileSystemException {
    val start = from.toNio().toString()
    val end = to.toNio().toString()
    val moved = { text: String? ->
        when {
            text == start -> end
            // The root's own path ends in the separator that follows [start].
            text?.startsWith("$start/") == true -> end.removeSuffix("/") + text.removePrefix(start)
            else -> text
        }
    }
    val file = moved(file)
    val other = moved(otherFile)
    return when (this) {
        is AccessDeniedException -> AccessDeniedException(file, other, reason)
        is NoSuchFileException -> NoSuchFileException(file, other, reason)
        is FileAlreadyExistsException -> FileAlreadyExistsException(file, other, reason)
        is DirectoryNotEmptyException -> DirectoryNotEmptyException(file)
        is FileSystemLoopException -> FileSystemLoopException(file)
        is NotDirectoryException -> NotDirectoryException(file)
        is NotLinkException -> NotLinkException(file, other, reason)
        is AtomicMoveNotSupportedException -> AtomicMoveNotSupportedException(file, other, reason)
        else -> FileSystemException(file, other, reason)
    }
}
