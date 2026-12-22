package com.fromwau.kern.fs

import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.getOrElse
import com.fromwau.kern.result.map
import com.fromwau.kern.result.mapError
import com.fromwau.kern.result.onError
import com.fromwau.kern.text.encodeUtf8
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.time.Instant

/**
 * Where a streamed write's content goes, handed to the block of [Path.writeStreamed] or [Writer.writeStreamed] for as
 * long as it runs. Use it from one thread at a time.
 *
 * The first write that fails sticks: every later one answers that same error without writing, and the call answers it
 * too, with nothing placed, even when the block goes on and returns normally. Once the block has ended, a write is
 * [FileError.Closed].
 */
public interface FileOut {
    /**
     * Writes [bytes] after what was written before.
     *
     * @return `Ok` once taken; [FileError.WriteFailed] when the file could not be written, or the failure an earlier
     *   write answered; [FileError.Closed] after the block ended.
     */
    public fun write(bytes: ByteArray): EmptyResult<FileError>
}

/** Writes [text] as UTF-8, as [FileOut.write] writes bytes, with the same answers. */
public fun FileOut.writeText(text: String): EmptyResult<FileError> = write(text.encodeUtf8())

/** Writes [text] as UTF-8 and then `\n`, as [AppendFile.appendLine] appends a line, with [FileOut.write]'s answers. */
public fun FileOut.writeLine(text: String): EmptyResult<FileError> = write("$text\n".encodeUtf8())

/**
 * Replaces this file's content with what [fill] writes into the [FileOut] it is handed, a piece at a time, so a file
 * too large to hold in memory is never held whole. It is [writeBytes] for content that arrives in parts: the same
 * [mode], folders, permissions, checks and answers, and the same leftovers when the process is killed.
 *
 * By rename, the content goes into the temp beside the file while [fill] runs, and nothing is placed until [fill]
 * returns, so readers see the old file or the new whole. In place, [WriteMode.InPlace] or [WriteMode.Auto] falling
 * back to it, [fill] writes into the file itself, so readers may see it partial while [fill] runs, and a failure
 * copies the backup back.
 *
 * A throw out of [fill], or a `return` out of the enclosing function, removes the temp, or puts the file back as it
 * was in place, and places nothing. What [fill] throws is not caught: it is rethrown once that is done. When an
 * in-place file could not be put back, its backup stays beside it, where [leftoversIn] finds it as a
 * [Leftover.Backup], and a rethrown exception carries why as a suppressed one.
 *
 * ```kotlin
 * report.writeStreamed { out ->
 *     // A failed line fails the whole write, so each answer can go unread.
 *     for (row in rows) {
 *         val _ = out.writeLine(row.toCsv())
 *     }
 * }.onError { println("report not written: $it") }
 * ```
 *
 * A [WriteMode.Atomic] write that would lose the file's links, owner, group or attributes is refused before [fill]
 * runs, as [writeBytes] refuses it.
 *
 * @param mode how the file is replaced, as [writeText] describes.
 * @param ownerOnly leaves the file readable and writable by its owner alone, `600`, as [writeText] describes.
 * @param executable gives the file an execute bit for each class that may read it, as [writeText] describes.
 * @param modifiedAt gives the file this modification time once its content is written; null leaves the time the write
 *   gives it.
 * @param unchangedSince refuses the write when the file is no longer the one this stamp describes, as [writeText]
 *   compares it: before [fill] runs and again right before the rename, or before an in-place write empties the file.
 * @param fill writes the content through the [FileOut] it is handed, and must not keep it: once [fill] ends, a write is
 *   [FileError.Closed].
 * @return the [Written] way with the info of the file written, as [writeBytes] answers; the first failed
 *   [FileOut.write], [FileError.WriteFailed] with the temp as its [FailedAt.Temp] by rename, with nothing placed;
 *   [FileError.RestoreFailed] when an in-place write failed and its backup could not be copied back; otherwise what
 *   [writeBytes] answers.
 */
public inline fun Path.writeStreamed(
    mode: WriteMode = WriteMode.Auto,
    ownerOnly: Boolean = false,
    executable: Boolean = false,
    modifiedAt: Instant? = null,
    unchangedSince: FileStamp? = null,
    fill: (out: FileOut) -> Unit,
): Result<Written, FileError.WriteFileError> {
    val write = beginStreamed(mode, ownerOnly, executable, modifiedAt, unchangedSince).getOrElse { return Err(it) }
    return write.fillAndFinish(fill) { it.finish() }
}

/**
 * Replaces the file [name] with what [fill] writes into the [FileOut] it is handed, a piece at a time, as
 * [Path.writeStreamed] writes a path and under the rules of [writeBytes]: renamed over the file once [fill] returns,
 * or written into the file itself with [inPlace], where readers may see it partial while [fill] runs.
 *
 * A throw out of [fill], or a `return` out of the enclosing function, removes the temp, or puts the file back as it
 * was in place, and places nothing. What [fill] throws is rethrown once that is done. When an in-place file could
 * not be put back, its backup stays beside it, where [leftoversIn] finds it as a [Leftover.Backup], and a rethrown
 * exception carries why as a suppressed one. Before the new file takes the name, the root is checked once more, so a
 * root replaced while [fill] ran is [FileError.FolderReplaced], and one a private or trusted writer may no longer keep
 * to is [FileError.Refused], each with nothing placed. A write whose root was replaced is undone in the folder the root
 * went to where a [Writer] holds its folders open. On Windows, Node.js and WASI, and without `/proc` on the JVM and
 * Android, it stays there: the temp as a [Leftover.Temp] that [leftoversIn] finds, and an [inPlace] file as written,
 * with its backup a [Leftover.Backup].
 *
 * ```kotlin
 * data.writeStreamed("exports/log.txt") { out ->
 *     for (event in events) {
 *         val _ = out.writeLine(event.toString())
 *     }
 * }.onError { println("not exported: $it") }
 * ```
 *
 * @param inPlace writes into the file itself, as [writeText] describes.
 * @param executable gives the file an execute bit for each class that may read it.
 * @param replaceLink puts the new file in place of a symlink at [name], which is otherwise refused.
 * @param modifiedAt gives the file this modification time once its content is written.
 * @param fill writes the content through the [FileOut] it is handed, and must not keep it: once [fill] ends, a write is
 *   [FileError.Closed].
 * @return the [Written] way with the info of the file written; the first failed [FileOut.write], with nothing placed;
 *   [FileError.FolderReplaced] when the root was replaced before or while [fill] ran; [FileError.Refused] when a
 *   private or trusted writer's root may no longer be kept to; [FileError.RestoreFailed] when an in-place file could
 *   not be put back, ahead of either; otherwise what [writeBytes] answers.
 */
public inline fun Writer.writeStreamed(
    name: String,
    inPlace: Boolean = false,
    executable: Boolean = false,
    replaceLink: Boolean = false,
    modifiedAt: Instant? = null,
    fill: (out: FileOut) -> Unit,
): Result<Written, FileError> {
    val write = beginStreamed(name, inPlace, executable, replaceLink, modifiedAt).getOrElse { return Err(it) }
    return write.fillAndFinish(fill) { finishStreamed(it) }
}

/** [writeStreamed] for a name [Writer.list] gave, which may not be text. */
public inline fun Writer.writeStreamed(
    name: OsString,
    inPlace: Boolean = false,
    executable: Boolean = false,
    replaceLink: Boolean = false,
    modifiedAt: Instant? = null,
    fill: (out: FileOut) -> Unit,
): Result<Written, FileError> {
    val write = beginStreamed(name, inPlace, executable, replaceLink, modifiedAt).getOrElse { return Err(it) }
    return write.fillAndFinish(fill) { finishStreamed(it) }
}

/** Begins [Path.writeStreamed], or answers why it could not. */
@PublishedApi
internal fun Path.beginStreamed(
    mode: WriteMode,
    ownerOnly: Boolean,
    executable: Boolean,
    modifiedAt: Instant?,
    unchangedSince: FileStamp?,
): Result<StreamedWrite, FileError.WriteFileError> =
    beginWrite(mode, ownerOnly, executable = executable, modifiedAt = modifiedAt, unchangedSince = unchangedSince)
        .map { StreamedWrite(it) }

/** Called by each [Writer.beginStreamed] while it is set, once its session is open and before the write begins. */
@OptIn(ExperimentalAtomicApi::class)
internal val testBeforeBegin = AtomicReference<(() -> Unit)?>(null)

/**
 * Begins [Writer.writeStreamed] in a session held open until the write ends, since a held temp is renamed through its
 * folder; or answers why it could not, with the session closed.
 */
@PublishedApi
internal fun Writer.beginStreamed(
    name: String,
    inPlace: Boolean,
    executable: Boolean,
    replaceLink: Boolean,
    modifiedAt: Instant?,
): Result<StreamedWrite, FileError> = refusedText(name, makes = true)
    ?: beginStreamed(OsString(name), inPlace, executable, replaceLink, modifiedAt)

/** [beginStreamed] for a name given as units. */
@PublishedApi
@OptIn(ExperimentalAtomicApi::class)
internal fun Writer.beginStreamed(
    name: OsString,
    inPlace: Boolean,
    executable: Boolean,
    replaceLink: Boolean,
    modifiedAt: Instant?,
): Result<StreamedWrite, FileError> {
    val session = openNamedSession(name, makes = true).getOrElse { return Err(it) }
    testBeforeBegin.load()?.invoke()
    return when (val begun = beginWrite(session, name, inPlace, executable, replaceLink, kept = null, modifiedAt)) {
        is Result.Success -> Ok(StreamedWrite(begun.value, held = session, shown = ::shown))
        is Result.Error -> {
            val failure = failedWrite(begun.error)
            session.close()
            Err(shown(failure))
        }
    }
}

/** Finishes [write] once the root proved to be the folder this writer was made for, as every call checks it. */
@PublishedApi
internal fun Writer.finishStreamed(write: StreamedWrite): Result<Written, FileError> {
    checkRoot().onError { replaced -> return Err(restoreFailedOr(write.abandon()?.let(::shown)) { replaced }) }
    return write.finish().mapError(::shown)
}

/**
 * Runs [fill] on this write and then [finish], or abandons the write on every other way out of [fill], a `return` out
 * of it included; what [fill] throws is rethrown once the write is abandoned, with why it could not be undone added
 * as suppressed.
 */
@PublishedApi
internal inline fun <E : FileError> StreamedWrite.fillAndFinish(
    fill: (out: FileOut) -> Unit,
    finish: (StreamedWrite) -> Result<Written, E>,
): Result<Written, E> {
    try {
        fill(this)
        return finish(this)
    } catch (e: Throwable) {
        abandon()?.exception?.let { e.addSuppressed(it) }
        throw e
    } finally {
        val _ = abandon()
    }
}

/**
 * The [FileOut] of [open], whose errors this answers as [shown] names them, holding [held] open until the write ends.
 * Its first failed write is kept, and answered by every later write and by [finish].
 */
@PublishedApi
internal class StreamedWrite(
    private val open: OpenWrite,
    private val held: AutoCloseable? = null,
    private val shown: (FileError) -> FileError = { it },
) : FileOut {
    private var failure: Exception? = null
    private var failed: FileError? = null
    private var ended = false

    override fun write(bytes: ByteArray): EmptyResult<FileError> {
        if (ended) return Err(shown(FileError.Closed(open.path)))
        failed?.let { return Err(it) }
        return try {
            failingAt(open.at) { open.sink.write(bytes) }
            Ok(Unit)
        } catch (e: Exception) {
            failure = e
            Err(shown(e.writeError(open.path)).also { failed = it })
        }
    }

    /** Places what was written, or undoes it all and answers the first failed write. */
    fun finish(): Result<Written, FileError.WriteFileError> = ending {
        val failed = failure ?: return@ending open.finish()
        Err(open.fail(failed))
    }

    /** Undoes the write, unless it already ended: why the file could not be put back, or null. */
    fun abandon(): FileError.RestoreFailed? = if (ended) null else ending { open.abandon() }

    private inline fun <T> ending(block: () -> T): T {
        ended = true
        try {
            return block()
        } finally {
            held?.closeQuietly()
        }
    }
}
