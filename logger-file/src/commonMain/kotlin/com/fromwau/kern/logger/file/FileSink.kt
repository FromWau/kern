package com.fromwau.kern.logger.file

import com.fromwau.kern.fs.AppendFile
import com.fromwau.kern.fs.AppendState
import com.fromwau.kern.fs.FileAccess
import com.fromwau.kern.fs.FileError
import com.fromwau.kern.fs.FileType
import com.fromwau.kern.fs.Writer
import com.fromwau.kern.fs.access
import com.fromwau.kern.fs.giveAccess
import com.fromwau.kern.fs.openAppend
import com.fromwau.kern.fs.openAppendPrivately
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.logger.BatchSink
import com.fromwau.kern.logger.CheckedSink
import com.fromwau.kern.logger.DropPolicy
import com.fromwau.kern.logger.LogEntry
import com.fromwau.kern.logger.LogFormat
import com.fromwau.kern.logger.SinkConfig
import com.fromwau.kern.logger.SinkError
import com.fromwau.kern.logger.SinkFailure
import com.fromwau.kern.logger.lineRenderer
import com.fromwau.kern.logger.reportBySink
import com.fromwau.kern.logger.reportDroppedBySink
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.errorOrNull
import com.fromwau.kern.result.getOrElse
import com.fromwau.kern.result.getOrNull
import com.fromwau.kern.result.onError
import com.fromwau.kern.result.onSuccess
import com.fromwau.kern.text.InternalKernApi
import com.fromwau.kern.text.encodeUtf8
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.atomicfu.locks.reentrantLock
import kotlinx.atomicfu.locks.withLock

/** How long a [FileSink] trusts that its path still names the file it has open. */
internal val FILE_CHECK_INTERVAL: Duration = 100.milliseconds

/**
 * How long a [FileSink] writes on after a roll that failed before it tries again, and how long it waits for another
 * process before that counts as failed.
 */
internal val ROLL_RETRY_INTERVAL: Duration = 1.seconds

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
 *
 * @param path the file to append to.
 * @param format [LogFormat.JSON] for a log shipper, [LogFormat.TEXT] for a person, or a [LogFormat] of your own.
 * @param name names the sink in errors and health; unique within a logger's config.
 * @param onFailure what happens to an entry the file refused: retried after a second by default. For a path the user
 *   typed, pass [SinkFailure.Drop], so a path that cannot be opened does not hold up a close for its whole timeout.
 * @param capacity how many entries may wait for the file, and how many lines of a deleted file are written again.
 * @param drop which waiting entry gives way when more than [capacity] wait.
 * @param rolling the size at which the sink starts a new file, and how many old ones it keeps; null, the default, for
 *   one file that is never rolled.
 */
public class FileSink(
    public val path: Path,
    public val format: LogFormat = LogFormat.TEXT,
    override val name: String = "file:$path",
    override val onFailure: SinkFailure = SinkFailure.Retry(),
    override val capacity: Int = 10_000,
    override val drop: DropPolicy = DropPolicy.LeastSevere,
    public val rolling: Rolling? = null,
) : BatchSink, CheckedSink {
    init {
        loadFileSink()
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
    ) : this(writer.root / name, format, sinkName, onFailure, capacity, drop, rolling) {
        // The sink notices a moved or deleted file itself, so each reopen is one more plain open through the writer.
        carriesAccess = !writer.isPrivate
        openFile = { _, privately ->
            if (privately) writer.openAppendPrivately(name) else writer.openAppend(name, replaceLink = true)
        }
        rollCalls = WriterRollCalls(writer, name)
    }

    // Test seams, set before the sink is configured. Kept out of the constructor, which a user's mistyped call lists.
    internal var timeSource: TimeSource = TimeSource.Monotonic
    internal var openFile: (path: Path, privately: Boolean) -> Result<AppendFile, FileError> =
        { path, privately -> if (privately) path.openAppendPrivately() else path.openAppend() }
    internal var rollCalls: RollCalls = PathRollCalls(path)
    internal var report: (String) -> Unit = ::reportBySink

    // A private writer keeps every file to its owner, whatever someone did to the last one.
    private var carriesAccess = true

    @InternalKernApi
    override val settingsProblem: String? get() = rolling?.problem

    private val limit: Rolling? = rolling?.takeIf { it.problem == null }

    // One FileSink may be in two loggers, each with its own worker.
    private val lock = reentrantLock()
    private val render = lineRenderer(format)
    private var file: AppendFile? = null

    // Until when the path is trusted to name the open file. Null has it looked up before the next write, as when a
    // full heap stopped an open halfway.
    private var nextCheck: TimeMark? = null

    // How large the open file is, kept only for rolling: looked up with each check of the path, and counted in between.
    private var size = 0L

    // Who could reach the file opened last, which goes for the next one too.
    private var access: FileAccess? = null

    // Set by a roll that did not happen, which waits until then.
    private var nextRoll: TimeMark? = null
    private var rollFailing = false

    // For another process that holds the lock a roll takes, which a roll needs for far less than a second.
    private val rollOfOther = Patience()

    // For a process of another user that made the log which follows the open file and has not let this user in yet.
    private val newLogOfOther = Patience()

    // Set once the open file was moved to its number but no new one could be opened, so it is still the one written.
    private var rolledAway = false

    // Set by a failed append, which may have left part of a line behind for the next one to end.
    private var lastAppendFailed = false

    // The lines appended since the path was last seen naming the open file, to write again if the file was deleted.
    private val kept = ArrayDeque<Line>()
    private var lastKept: TimeMark? = null
    private var unkept: Gap? = null
    private var rewriteKept = false

    // How many kept lines a write cut short already wrote again, so they are not written a third time; a kept line it
    // cut counts while its rest waits, and stops counting once that rest is let go.
    private var rewritten = 0

    // What a write cut short left of a line, to go first into the file it began in, which stays open for it.
    private var cut: Cut? = null

    // The entries a write cut short put in the file, which retries of their batch leave out. Each leaves once a write
    // carrying it succeeds or it is given up, so only entries a retry may still bring are here.
    private val landed = HashSet<Landed>()

    // Entries given up while another logger's write held lock, forgotten by whoever holds it next.
    private val forgetLock = reentrantLock()
    private var toForget = ArrayList<LogEntry>()

    /** How many entries this sink remembers as put in the file by a write cut short. */
    internal val landedCount: Int
        get() = lock.withLock {
            forgetGivenUp()
            landed.size
        }

    /** How many entries given up while a write held the sink are still waiting to be forgotten. */
    internal val forgetsWaiting: Int
        get() = forgetLock.withLock { toForget.size }

    override fun write(entry: LogEntry, config: SinkConfig): EmptyResult<SinkError> =
        appendLines(listOf(entry), config)

    override fun writeBatch(entries: List<LogEntry>, config: SinkConfig): EmptyResult<SinkError> =
        appendLines(entries, config)

    override fun givenUp(entries: List<LogEntry>) {
        // Never waits for lock, which a write holds through its file I/O however long that hangs.
        if (!lock.tryLock()) {
            forgetLock.withLock { toForget.addAll(entries) }
            return
        }
        try {
            forgetGivenUp()
            forgetLanded(entries)
        } finally {
            lock.unlock()
        }
    }

    private fun line(entry: LogEntry, config: SinkConfig) =
        Line("${render(entry, config.timestamp)}\n".encodeUtf8(), entry.timestamp, entry)

    private fun appendLines(entries: List<LogEntry>, config: SinkConfig): EmptyResult<SinkError> {
        val failure = lock.withLock {
            forgetGivenUp()
            forgetKeptAfterQuietSpell()
            // The same entry objects come back only when their batch is retried.
            val failed = append { entries.unlanded().map { line(it, config) } }
            if (failed == null) forgetLanded(entries)
            failed
        }
        return if (failure == null) Ok(Unit) else Err(SinkError.Dropped(failure))
    }

    override fun close(): EmptyResult<SinkError> {
        val failure = lock.withLock {
            forgetGivenUp()
            forgetKeptAfterQuietSpell()
            val ended = if (cut != null) endCut() else null
            file?.let { settleKept(it.state().getOrNull()) }
            val finished = closeHandle()
            // No later write may come to carry them, so they are written now, or counted as dropped.
            val rewrote = if (rewriteKept) writePendingNow() else null
            ended ?: rewrote ?: finished
        }
        return if (failure == null) Ok(Unit) else Err(SinkError.Dropped(failure))
    }

    private fun List<LogEntry>.unlanded(): List<LogEntry> =
        if (landed.isEmpty()) this else filterNot { Landed(it) in landed }

    private fun forgetLanded(entries: List<LogEntry>) {
        if (landed.isNotEmpty()) entries.forEach { landed -= Landed(it) }
    }

    private fun forgetGivenUp() {
        val given = forgetLock.withLock { toForget.takeIf { it.isNotEmpty() }?.also { toForget = ArrayList() } }
        given?.let(::forgetLanded)
    }

    /**
     * Ends the line a write cut short with its rest, in the file it began in. Once the path names another file or none,
     * lets go of the rest instead, as a write would, but opens no new file for it. Returns why that failed, or null.
     */
    private fun endCut(): FileError? {
        val open = file
        if (open != null && open.state().keepsFile()) return appendTo(open, emptyList())
        forgetRest()
        return null
    }

    /**
     * Writes the kept lines to the file at [path], or counts those it did not write whole as dropped; returns why that
     * failed, or null.
     */
    private fun writePendingNow(): FileError? {
        val failure = when (val opened = openPath()) {
            is Result.Success -> {
                val handle = opened.value
                val pieces = handle.pieces(emptyList())
                val appended = handle.append(pieces.bytes()).errorOrNull()
                if (appended is FileError.PartlyWritten) rewritten += pieces.wholeRewrites(appended.written)
                val finished = handle.finish().errorOrNull()
                appended ?: finished
            }
            is Result.Error -> opened.error
        }
        if (failure != null) dropKept() else forgetKept()
        rewriteKept = false
        lastAppendFailed = failure != null
        return failure
    }

    /** How many kept lines written again went in whole when a write of these pieces stopped after [written] bytes. */
    private fun List<Piece>.wholeRewrites(written: Long): Int {
        var end = 0L
        return count { piece ->
            end += piece.bytes.size
            piece.kind == Kind.Rewrite && end <= written
        }
    }

    /**
     * Appends [lines] to the file open for [path], opening one if needed. They are asked for once the file is open,
     * since finding the path names another file than the one a line was cut in puts that line back among them.
     */
    private fun append(lines: () -> List<Line>): FileError? = when (val opened = open()) {
        is Result.Success -> appendRolling(opened.value, lines())
        is Result.Error -> {
            lastAppendFailed = true
            opened.error
        }
    }

    /**
     * Appends [lines] to [open] in one write, unless the file is full before the last: then the rest goes to the next
     * file. When one of several writes fails, the retry of the batch leaves out the lines of those before it.
     */
    private fun appendRolling(
        open: AppendFile,
        lines: List<Line>,
    ): FileError? {
        var handle = open
        var rest = lines
        while (true) {
            val next = rest.firstOrNull()
            val rolled = if (next != null && isFullFor(next)) roll(handle, next) else Ok(handle)
            val failure = when (rolled) {
                is Result.Success -> {
                    handle = rolled.value
                    val fitting = rest.subList(0, countThatFits(rest))
                    appendTo(handle, fitting).also { if (it == null) rest = rest.subList(fitting.size, rest.size) }
                }
                is Result.Error -> rolled.error
            }
            if (failure != null) {
                lines.subList(0, lines.size - rest.size).forEach { landed += Landed(it.entry) }
                return failure
            }
            if (rest.isEmpty()) return null
        }
    }

    /** Whether [next] would take the open file past the limit. An empty file takes any entry, however large. */
    private fun isFullFor(next: Line): Boolean {
        val most = limit?.maxBytes ?: return false
        // The rest of a cut line may go only into the file it began in, so that file is not left before it is in.
        return cut == null && size > 0 && size + next.bytes.size > most && mayRoll()
    }

    private fun mayRoll(): Boolean = nextRoll?.hasNotPassedNow() != true

    /** How many of [lines] go into the open file before the next roll: at least one, and all while none may happen. */
    private fun countThatFits(lines: List<Line>): Int {
        val most = limit?.maxBytes ?: return lines.size
        if (lines.isEmpty() || !mayRoll()) return lines.size
        var total = size + (cut?.left?.size ?: 0)
        if (rewriteKept) kept.drop(rewritten).forEach { total += it.bytes.size }
        val firstOver = lines.indexOfFirst { line ->
            total += line.bytes.size
            total > most
        }
        return if (firstOver < 0) lines.size else maxOf(firstOver, 1)
    }

    /**
     * Moves the file [handle] has open to its number and returns a new one at [path], or [handle] itself to write on
     * where that did not work. An error is one the old file reported only as it was closed.
     */
    private fun roll(
        handle: AppendFile,
        next: Line,
    ): Result<AppendFile, FileError> {
        val keep = limit?.keep ?: return Ok(handle)
        val files = rollCalls.files().getOrElse { error ->
            // Another process has moved the log and not made the new one yet, which is no failed roll.
            return if (error is FileError.NotFound) lookAgain() else putOff(handle, error)
        }
        val lock = files.tryLock().getOrElse { error ->
            val isBusy = error is FileError.LockBusy && rollOfOther.lasts()
            return if (isBusy) waitForOther(handle) else putOff(handle, error)
        }
        rollOfOther.end()
        lock.use {
            val state = handle.state().getOrElse { return putOff(handle, it) }
            if (state != AppendState.Same) return lookAgain()
            // Another process or `copytruncate` may have changed the size since it was looked up.
            measure()
            if (!isFullFor(next)) return Ok(handle)
            files.shift(keep).onError { return putOff(handle, it) }
            rolledAway = true
            settleKept(AppendState.Moved)
            // Still locked, so no other process moves the new file on before it has the access of the old one.
            return openNext(handle)
        }
    }

    /** The file to write now that the path no longer names the open one. */
    private fun lookAgain(): Result<AppendFile, FileError> {
        nextCheck = timeSource.markNow()
        return open()
    }

    /** Opens a new file at [path] in place of [handle], which was moved to its number and is written on until then. */
    private fun openNext(handle: AppendFile): Result<AppendFile, FileError> {
        noteAccess(handle)
        val next = openPath().getOrElse { error ->
            return if (isBeingMade(error)) waitForOther(handle) else putOff(handle, error)
        }
        val failure = closeHandle()
        hold(next)
        rollFailing = false
        return if (failure == null) Ok(next) else Err(failure)
    }

    /**
     * Whether [error] says that the log at the path is still being made, so that the moved file is written on to: a
     * process of another user opens it to this one only once it is there. A log that stays closed to this user is an
     * error like any other.
     */
    private fun isBeingMade(error: FileError): Boolean {
        val isDenied = error is FileError.WriteFailed && error.cause == SystemCause.Denied
        return isDenied && rollCalls.info(number = 0) is Result.Success && newLogOfOther.lasts()
    }

    /** Writes on to [handle] while another process is at work on the log, until the next look at the path. */
    private fun waitForOther(handle: AppendFile): Result<AppendFile, FileError> {
        nextRoll = timeSource.markNow() + FILE_CHECK_INTERVAL
        return Ok(handle)
    }

    /** Leaves the roll that failed with [error] for later and writes on to [handle]. */
    private fun putOff(
        handle: AppendFile,
        error: FileError,
    ): Result<AppendFile, FileError> {
        nextRoll = timeSource.markNow() + ROLL_RETRY_INTERVAL
        if (!rollFailing) report("could not roll its file, so it writes on to it and tries again later: $error")
        rollFailing = true
        return Ok(handle)
    }

    /**
     * Opens the file at [path]. A new one in place of another is reached by those who could reach that one, and until
     * then by its owner alone. One already there keeps the mode that whoever made it chose.
     */
    private fun openPath(): Result<AppendFile, FileError> {
        val isNew = rollCalls.info(number = 0).errorOrNull() is FileError.NotFound
        val given = if (isNew) access ?: accessBefore() else null
        // Also a file that is there, since another process may move it before it is opened here.
        return openFile(path, !isNew || given != null)
            .onSuccess { if (given != null && carriesAccess) it.giveAccess(given) }
    }

    /** Who could reach the log before this sink: a stop in the middle of a roll leaves it at number 1. */
    private fun accessBefore(): FileAccess? {
        if (limit == null) return null
        // Anything but a file there is no log that was rolled.
        val rolled = rollCalls.info(number = 1).getOrNull()?.takeIf { it.type == FileType.Regular }
        // Only the open file tells its group and its access control list, and it may not be this user's to open.
        return rolled?.permissions?.let { rollCalls.openRolled().getOrNull()?.use { it.access() } ?: FileAccess(it) }
    }

    private fun noteAccess(opened: AppendFile?) {
        opened?.access()?.let { access = it }
    }

    private fun hold(opened: AppendFile) {
        file = opened
        nextCheck = null
        noteAccess(opened)
        trustPath()
        rollOfOther.end()
        newLogOfOther.end()
        size = 0
        measure()
    }

    /** Takes the path to name the open file until the next look at it. */
    private fun trustPath() {
        nextCheck = timeSource.markNow() + FILE_CHECK_INTERVAL
    }

    /** Looks up how large the open file is; one that cannot be looked up counts on from what is known. */
    private fun measure() {
        if (limit != null) rollCalls.info(number = 0).onSuccess { size = it.size }
    }

    /** Appends [newLines] to [handle] in one write, after what [pieces] says must come first. */
    private fun appendTo(handle: AppendFile, newLines: List<Line>): FileError? {
        val pieces = handle.pieces(newLines)
        val bytes = pieces.bytes()
        val failure = handle.append(bytes).errorOrNull()
        if (failure != null) {
            lastAppendFailed = true
            val state = handle.state().getOrNull()
            settleWritten(pieces, (failure as? FileError.PartlyWritten)?.written ?: 0L, state)
            // A lookup that fails keeps a cut line's file, as open does, so its kept lines wait for the next lookup.
            if (state != null || cut == null) settleKept(state)
            // Otherwise the handle goes too, so the next attempt reopens and a deleted directory recovers once
            // recreated.
            if (cut == null) {
                val _ = closeHandle()
            }
            return failure
        }
        size += bytes.size
        lastAppendFailed = false
        rewriteKept = false
        rewritten = 0
        cut?.let { if (it.isNew) keep(it.line) }
        cut = null
        newLines.forEach(::keep)
        return null
    }

    /**
     * Takes note of what a write of [pieces] put in the file before it was cut short after [written] bytes: the lines
     * it wrote whole count as written and a retry leaves them out, and what it left of a line goes first into the same
     * file. Once [state] says the path names another file or none, a cut line is written whole again instead; a null
     * [state], one that could not be looked up, keeps it for this file.
     */
    private fun settleWritten(
        pieces: List<Piece>,
        written: Long,
        state: AppendState?,
    ) {
        var start = 0L
        for (piece in pieces) {
            val end = start + piece.bytes.size
            if (start < written) {
                val wentIn = minOf(written, end) - start
                wrote(piece, left = piece.bytes.copyOfRange(wentIn.toInt(), piece.bytes.size))
            }
            start = end
        }
        if (state != null && state != AppendState.Same) forgetRest()
    }

    /** Lets go of what a write cut short left of a line, now that the path names another file than the one it began. */
    private fun forgetRest() {
        dropRest()
        // What went into a file the path no longer names is written again, whole, into the next one.
        rewritten = 0
    }

    /** Lets go of what a write cut short left of a line, which is then written whole again. */
    private fun dropRest() {
        val dropped = cut ?: return
        if (dropped.isNew) landed -= Landed(dropped.line.entry) else rewritten--
        cut = null
    }

    /** Takes note that [piece] went into the file but for [left], which is empty once it went in whole. */
    private fun wrote(
        piece: Piece,
        left: ByteArray,
    ) {
        val whole = left.isEmpty()
        when (piece.kind) {
            // The line break that ends a torn line is one byte, so only the rest of a cut line is ever cut again.
            Kind.Rest -> cut?.let { rest ->
                cut = if (whole) {
                    if (rest.isNew) keep(rest.line)
                    null
                } else {
                    Cut(left, rest.line, rest.isNew)
                }
            }
            Kind.Rewrite -> {
                rewritten++
                if (!whole) cut = Cut(left, checkNotNull(piece.line), isNew = false)
            }
            Kind.New -> {
                // New lines follow every kept line written again, so those are all in the file by now.
                rewriteKept = false
                rewritten = 0
                val line = checkNotNull(piece.line)
                landed += Landed(line.entry)
                if (whole) keep(line) else cut = Cut(left, line, isNew = true)
            }
        }
    }

    private fun open(): Result<AppendFile, FileError> {
        file?.let { open ->
            val opensNext = rolledAway && mayRoll()
            // The rest of a cut line may go only into the file it began in, so that is checked every time.
            if (cut == null && !opensNext && nextCheck?.hasNotPassedNow() == true) return Ok(open)
            val looked = open.state()
            val state = looked.getOrNull()
            // Once deleted, the moved file is left as any other deleted one, or what is written to it is lost.
            if (rolledAway && state != AppendState.Deleted) {
                settleKept(AppendState.Moved)
                trustPath()
                return if (opensNext && cut == null) openNext(open) else Ok(open)
            }
            if (looked.keepsFile()) {
                if (state == AppendState.Same) {
                    settleKept(state)
                    measure()
                }
                trustPath()
                return Ok(open)
            }
            if (state == AppendState.Moved) return follow(open)
            if (cut != null) forgetRest()
            settleKept(state)
            closeHandle()?.let { return Err(it) }
        }

        val opened = openPath()
        if (opened is Result.Success) hold(opened.value)
        return opened
    }

    /** Opens the log that follows [moved], which was moved away, or answers [moved] while that is being made. */
    private fun follow(moved: AppendFile): Result<AppendFile, FileError> {
        noteAccess(moved)
        val opened = openPath()
        settleKept(AppendState.Moved)
        if (opened is Result.Error && isBeingMade(opened.error)) {
            trustPath()
            return Ok(moved)
        }
        if (cut != null) forgetRest()
        val failure = closeHandle()
        if (opened is Result.Success) hold(opened.value)
        return if (failure == null) opened else Err(failure)
    }

    // A lookup that fails cannot tell whether the file was moved, so it is kept and asked again next time.
    private fun Result<AppendState, FileError>.keepsFile(): Boolean =
        this is Result.Error || getOrNull() == AppendState.Same

    /**
     * Lets go of kept lines older than the check interval, so a delete noticed after a quiet spell never brings them
     * back. Lines still waiting to be written again have reached no file, so they stay.
     */
    private fun forgetKeptAfterQuietSpell() {
        if (rewriteKept) return
        if (lastKept?.let { it.elapsedNow() > FILE_CHECK_INTERVAL } == true) forgetKept()
    }

    private fun keep(line: Line) {
        lastKept = timeSource.markNow()
        kept.addLast(line)
        if (kept.size > capacity) {
            val oldest = kept.removeFirst()
            unkept = unkept.plusLine(oldest.at)
        }
    }

    /**
     * Decides what becomes of the kept lines, given what [state] says happened to the file they went to, or null when
     * that could not be looked up.
     */
    private fun settleKept(state: AppendState?) {
        // Lines waiting to be written again have reached no file since, whatever became of this one.
        if (rewriteKept) return
        when (state) {
            AppendState.Deleted -> {
                rewriteKept = kept.isNotEmpty()
                unkept?.report()
                unkept = null
            }
            AppendState.Same, AppendState.Moved -> forgetKept()
            // Not knowing whether they reached a file that still exists, they are counted as dropped.
            AppendState.Unknown, AppendState.Closed, null -> dropKept()
        }
    }

    /** Counts every kept line not yet written again, and those already let go past [capacity], as dropped. */
    private fun dropKept() {
        kept.drop(rewritten).fold(unkept) { gap, line -> gap.plusLine(line.at) }?.report()
        forgetKept()
    }

    private fun forgetKept() {
        kept.clear()
        unkept = null
        rewritten = 0
    }

    /**
     * What goes into this file, [lines] last: the rest of a line a write cut short, or else the end of a line it tore
     * that this sink cannot finish, then the kept lines to write again.
     */
    private fun AppendFile.pieces(lines: List<Line>): List<Piece> = buildList {
        val rest = cut
        when {
            rest != null -> add(Piece(rest.left, rest.line, Kind.Rest))
            lastAppendFailed && !endsWithNewline() -> add(Piece("\n".encodeUtf8(), null, Kind.Rest))
        }
        if (rewriteKept) kept.drop(rewritten).forEach { add(Piece(it.bytes, it, Kind.Rewrite)) }
        lines.forEach { add(Piece(it.bytes, it, Kind.New)) }
    }

    private fun List<Piece>.bytes(): ByteArray {
        val all = ByteArray(sumOf { it.bytes.size })
        var at = 0
        forEach { piece ->
            piece.bytes.copyInto(all, at)
            at += piece.bytes.size
        }
        return all
    }

    // The torn line stays as it is, since truncating could cut another process's entries; ending it keeps the next
    // entry readable on a line of its own. A file this sink may only append to has no torn line it could see.
    private fun AppendFile.endsWithNewline(): Boolean = when (val last = lastByte()) {
        is Result.Success -> last.value?.let { it == '\n'.code.toByte() } ?: true
        is Result.Error -> true
    }

    /** Finishes the open file, so a failure only its sync or close reports is seen: returns it, or null. */
    private fun closeHandle(): FileError? {
        noteAccess(file)
        val failure = file?.finish()?.errorOrNull()
        file = null
        rolledAway = false
        // Only the file it began in may take the rest of a cut line.
        dropRest()
        return failure
    }

    /**
     * How long something another process does is waited for: [ROLL_RETRY_INTERVAL] of looking at it. A quiet spell
     * between two looks counts as one [FILE_CHECK_INTERVAL], since what is met after it may be new. It counts at all so
     * that a sink that seldom writes gives up too.
     */
    private inner class Patience {
        private var lastLook: TimeMark? = null
        private var waited = Duration.ZERO

        fun lasts(): Boolean {
            lastLook?.let { waited += minOf(it.elapsedNow(), FILE_CHECK_INTERVAL) }
            lastLook = timeSource.markNow()
            return waited < ROLL_RETRY_INTERVAL
        }

        fun end() {
            lastLook = null
            waited = Duration.ZERO
        }
    }

    private class Line(val bytes: ByteArray, val at: Instant, val entry: LogEntry)

    /** [entry] told apart by identity, since two entries logged alike are equal yet each is its own line. */
    private class Landed(val entry: LogEntry) {
        override fun equals(other: Any?): Boolean = other is Landed && other.entry === entry

        // Forwarded entries keep their caller's timestamp, which many may share.
        override fun hashCode(): Int {
            var hash = entry.timestamp.hashCode()
            hash = 31 * hash + entry.level.hashCode()
            hash = 31 * hash + entry.tag.hashCode()
            return 31 * hash + entry.message.hashCode()
        }
    }

    /** What a part of a write is: the rest of a cut line or a line break, a kept line written again, or a new line. */
    private enum class Kind { Rest, Rewrite, New }

    private class Piece(val bytes: ByteArray, val line: Line?, val kind: Kind)

    /** The [left] of [line] a write cut short, which was a new line, or else a kept one written again. */
    private class Cut(val left: ByteArray, val line: Line, val isNew: Boolean)

    /** Lines that never reached a file, between the first and the last one's timestamp. */
    private data class Gap(val count: Long, val from: Instant, val to: Instant) {
        fun report() = reportDroppedBySink(count, from, to)
    }

    private fun Gap?.plusLine(at: Instant): Gap =
        if (this == null) Gap(1, at, at) else Gap(count + 1, minOf(from, at), maxOf(to, at))
}
