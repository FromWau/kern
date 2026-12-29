package com.fromwau.kern.logger.file

import com.fromwau.kern.fs.FileError
import com.fromwau.kern.fs.Writer
import com.fromwau.kern.logger.BatchSink
import com.fromwau.kern.logger.DropPolicy
import com.fromwau.kern.logger.LogEntry
import com.fromwau.kern.logger.LogFormat
import com.fromwau.kern.logger.LogSink
import com.fromwau.kern.logger.SinkConfig
import com.fromwau.kern.logger.SinkError
import com.fromwau.kern.logger.SinkFailure
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.text.InternalKernApi
import kotlin.time.TimeSource

/**
 * Appends each entry to the file at [path], already resolved by you: kern opens exactly that path, never expands a
 * `~` and never picks a directory of its own. Missing parent directories are created. Take this for a file the user
 * picked, and the [Writer] constructor for your app's own log in one of its folders.
 *
 * ```kotlin
 * val file = FileSink(picked, onFailure = SinkFailure.Drop())
 * Log.configure { it.copy(sinks = it.sinks + ConfiguredSink(file)) }
 *     .onError { error -> Log.tag("App").w(error) { "no log file" } }
 * ```
 *
 * A lone entry is appended at once; entries waiting in the queue go out together, up to 256 lines in one write. Each
 * write holds only whole lines, so two processes logging to one local file never tear each other's lines, unless the
 * system cuts a write short. A failed write fails for all its lines, which [onFailure] retries or drops together; the
 * lines a write cut short already put in the file are left out of its retry, and the rest of the line it cut goes
 * into the same file first, so no line is in the file twice. Should that file be moved or deleted before then, the
 * line it cut stays torn there and a retry writes it whole into the new file. A retry is known by the same entry
 * objects coming back: should you call [write] or [writeBatch] yourself, retry with those, and pass failed entries
 * you stop retrying to [givenUp], or the sink remembers them until it is let go of.
 *
 * When logrotate moves the file away or someone deletes it, the sink notices on its next write, looking at most once
 * every ~100 ms, and starts a new file at [path], unless there is one, with the permissions and group of the file it
 * had open. Below a private [Writer] it is `600`. Lines written to a moved file before then stay in it. Lines written
 * to a deleted file in the ~100 ms before the deletion was noticed, up to [capacity] of them, are written again at
 * the start of the new file; any beyond that are counted as dropped. Lines written before that window went with the
 * deleted file: they are neither written again nor counted as dropped.
 *
 * With [rolling], the sink moves a full file away itself, as [Rolling] describes. Use that or logrotate, not both. A
 * roll that fails, such as in a folder you may not write to, loses nothing: the sink writes on to the file it has
 * open, says so once on standard error and tries again every second. A numbered file may be read, moved or deleted at
 * any time.
 *
 * On the JVM this needs Linux: elsewhere every write fails with [FileError.Unsupported].
 *
 * A failure is [SinkError.Dropped] carrying kern:fs's [FileError]: [FileError.WriteFailed] with its cause for a
 * refused write, such as on a full disk, [FileError.PartlyWritten] for a write cut short, and
 * [FileError.NotRegularFile] for a directory or device at [path]. A path that cannot be looked up, such as below a
 * folder this process may no longer search, leaves the sink writing to the file it has open. A rotated file, and the
 * open file on close, is synced to disk and closed, and a failure of either fails that write or that close. By
 * default the entry is retried every second until it is written. A close ends a line a write cut short, and writes
 * the lines of a deleted file again; one that cannot fails with the same error, and counts those lines of a deleted
 * file as dropped.
 */
// Two constructors and no primary one: every other constructor, even a private one, is listed to a user whose call
// matches none.
public class FileSink : BatchSink {
    private val appender: FileAppender

    /**
     * Appends each entry to the file at [path].
     *
     * @param path the file to append to.
     * @param format [LogFormat.JSON] for a log shipper, [LogFormat.TEXT] for a person, or a [LogFormat] of your own.
     * @param name names the sink in errors and health; unique within a logger's config.
     * @param onFailure what happens to an entry the file refused: retried after a second by default. For a path the
     *   user typed, pass [SinkFailure.Drop], so a path that cannot be opened does not hold up a close for its whole
     *   timeout.
     * @param capacity how many entries may wait for the file, and how many lines of a deleted file are written again.
     * @param drop which waiting entry gives way when more than [capacity] wait.
     * @param rolling the size at which the sink starts a new file, and how many old ones it keeps; null, the default,
     *   for one file that is never rolled.
     */
    public constructor(
        path: Path,
        format: LogFormat = LogFormat.TEXT,
        name: String = "file:$path",
        onFailure: SinkFailure = SinkFailure.Retry(),
        capacity: Int = 10_000,
        drop: DropPolicy = DropPolicy.LeastSevere,
        rolling: Rolling? = null,
    ) {
        appender = FileAppender(
            path,
            format,
            name,
            onFailure,
            capacity,
            drop,
            rolling,
            TimeSource.Monotonic,
            path.logCalls(),
        )
    }

    /**
     * Appends each entry to the file [name] below [writer]'s root, through [writer], as the way for an app's own log in
     * one of its folders: the folders on the way keep to the writer's root, and a symlink planted at [name] is
     * replaced by a new file rather than written through. Everything else is as for a [path].
     *
     * The sink borrows [writer]: you own it and close it, after the sink is closed, since each reopen of the file goes
     * through it and a closed writer fails that write with [FileError.Closed].
     *
     * ```kotlin
     * val state = dirs.state.writer().getOrElse { return warn(it) }
     * Log.configure { it.copy(sinks = it.sinks + ConfiguredSink(FileSink(state, "app.log"))) }
     *     .onError { error -> Log.tag("App").w(error) { "no log file" } }
     * // At exit, once the logger is closed:
     * state.close()
     * ```
     *
     * @param writer the writer on the folder the log lives in, kept open by you for as long as the sink is.
     * @param name the log file's name below [writer]'s root, such as `"logs/app.log"`. One [writer] refuses is that
     *   write's [FileError.InvalidRelativePath].
     * @param sinkName names the sink in errors and health, as `name` does for a [path].
     */
    public constructor(
        writer: Writer,
        name: String,
        format: LogFormat = LogFormat.TEXT,
        sinkName: String = "file:${writer.root / name}",
        onFailure: SinkFailure = SinkFailure.Retry(),
        capacity: Int = 10_000,
        drop: DropPolicy = DropPolicy.LeastSevere,
        rolling: Rolling? = null,
    ) {
        appender = FileAppender(
            writer.root / name,
            format,
            sinkName,
            onFailure,
            capacity,
            drop,
            rolling,
            TimeSource.Monotonic,
            writer.logCalls(name),
        )
    }

    /** The file it appends to. */
    public val path: Path get() = appender.path

    /** What each line looks like. */
    public val format: LogFormat get() = appender.format

    /** When it starts a new file; null for never. */
    public val rolling: Rolling? get() = appender.rolling

    override val name: String get() = appender.name

    override val onFailure: SinkFailure get() = appender.onFailure

    override val capacity: Int get() = appender.capacity

    override val drop: DropPolicy get() = appender.drop

    @InternalKernApi
    override fun refusalOf(configured: LogSink): String? = appender.refusalOf(configured)

    override fun write(entry: LogEntry, config: SinkConfig): EmptyResult<SinkError> = appender.write(entry, config)

    override fun writeBatch(entries: List<LogEntry>, config: SinkConfig): EmptyResult<SinkError> =
        appender.writeBatch(entries, config)

    override fun givenUp(entries: List<LogEntry>): Unit = appender.givenUp(entries)

    override fun close(): EmptyResult<SinkError> = appender.close()
}
