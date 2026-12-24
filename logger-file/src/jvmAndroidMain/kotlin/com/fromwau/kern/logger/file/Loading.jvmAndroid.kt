package com.fromwau.kern.logger.file

import com.fromwau.kern.fs.AppendFile
import com.fromwau.kern.fs.AppendState
import com.fromwau.kern.fs.FileError
import com.fromwau.kern.fs.FileInfo
import com.fromwau.kern.fs.FileLock
import com.fromwau.kern.fs.FileType
import com.fromwau.kern.fs.fileKeyOrNull
import com.fromwau.kern.fs.info
import com.fromwau.kern.fs.list
import com.fromwau.kern.fs.openAppend
import com.fromwau.kern.fs.tryLock
import com.fromwau.kern.fs.tryLockOwnerOnly
import com.fromwau.kern.fs.writer
import com.fromwau.kern.host.HostOs
import com.fromwau.kern.logger.LogEntry
import com.fromwau.kern.logger.LogFormat
import com.fromwau.kern.logger.LogLevel
import com.fromwau.kern.logger.SinkConfig
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.flatMap
import com.fromwau.kern.result.getOrNull
import com.fromwau.kern.result.map
import com.fromwau.kern.result.onSuccess
import java.nio.file.Files
import java.nio.file.Paths
import java.nio.file.StandardCopyOption
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

/**
 * The name of this process, a file of the process's own that Linux always has and that no name can be made beside or
 * below. It is opened and locked here, never written.
 */
private const val OWN_FOLDER = "/proc/self"
private const val OWN_FILE = "comm"

/** On JDK 27, loading keeps 1.7 MB of the heap. The rest is for what it lets go of, and for other threads meanwhile. */
private const val LOADING_HEAP = 8 * 1024 * 1024

private const val LOADING_STACK = 1024 * 1024L

private const val LOADING_MILLIS = 5_000L

// Guarded by the lock of this file, as LoadingThread.hasFailed is. No atomic, as in the logger's StackRoom: on JDK 17
// the first one made on a full stack breaks its class for good, for the whole program.
private var loading: LoadingThread? = null
private var heapRoom: ByteArray? = null

internal actual fun loadFileSink() {
    if (Thread.currentThread() is LoadingThread) return
    try {
        loadingThread().join(LOADING_MILLIS)
    } catch (_: InterruptedException) {
        Thread.currentThread().interrupt()
    } catch (_: OutOfMemoryError) {
        // No room to load anything now, so the next sink made tries again.
    }
}

@Synchronized
private fun loadingThread(): LoadingThread = loading?.takeUnless { it.hasFailed } ?: run {
    keep(ByteArray(LOADING_HEAP))
    keep(null)
    LoadingThread().also {
        it.start()
        loading = it
    }
}

/** Holds on to [room] until the next call: the compiler could leave out an array that nothing keeps. */
@Synchronized
private fun keep(room: ByteArray?) {
    heapRoom = room
}

@Synchronized
private fun markFailed(thread: LoadingThread) {
    thread.hasFailed = true
}

// A thread of its own, so a small stack or a file system that does not answer costs the caller no more than the wait.
private class LoadingThread : Thread(null, null, "kern-logger-file-loading", LOADING_STACK) {
    var hasFailed = false

    init {
        isDaemon = true
    }

    override fun run() {
        try {
            rehearse()
        } catch (_: Throwable) {
            markFailed(this)
        }
    }
}

/**
 * Writes, rolls, reopens and fails with sinks of its own, whose files are [OWN_FILE] in [folder] and names that cannot
 * be made there.
 */
internal fun rehearse(folder: String = OWN_FOLDER) {
    val own = Path("$folder/$OWN_FILE")
    // Only a real one is empty and yet has something to read. In an ordinary folder the opens below would make files.
    val found = own.info().getOrNull() ?: return
    if (found.type != FileType.Regular || found.size != 0L) return
    if (Files.readAllBytes(Paths.get("$folder/$OWN_FILE")).isEmpty()) return
    // What a move and a missing log need, as nothing is moved here.
    val _ = StandardCopyOption.ATOMIC_MOVE
    val _ = HostOs.Other
    val _ = own.list()
    val _ = fileKeyOrNull(Path("$folder/log"))
    val _ = Path("$folder/log").openAppend()
    exercise(FileSink(own, rolling = EVERY_LINE)) {
        own.tryLockOwnerOnly().onSuccess { it.close() }
        own.tryLock()
    }
    exercise(FileSink(own / "log"))
    val writer = Path(folder).writer(create = false).getOrNull() ?: return
    writer.use {
        exercise(FileSink(it, OWN_FILE, LogFormat.JSON, rolling = EVERY_LINE)) {
            it.tryLockOwnerOnly(OWN_FILE).onSuccess { lock -> lock.close() }
            it.tryLock(OWN_FILE)
        }
        exercise(FileSink(it, "$OWN_FILE/log"))
    }
}

private val EVERY_LINE = Rolling(maxBytes = 1, keep = 1)

/** Has [sink] write, roll with the lock [tryLock] gets, reopen, fail, recover and close. */
private fun exercise(
    sink: FileSink,
    tryLock: () -> Result<FileLock, FileError> = { Err(FileError.NotFound(sink.path)) },
) {
    val open = sink.openFile
    val time = TestTimeSource()
    var state = AppendState.Same
    var refusal: FileError? = null
    sink.timeSource = time
    sink.report = { _, _ -> }
    sink.openFile = { path, privately -> open(path, privately).map { UnwrittenFile(it, { state }, { refusal }) } }
    sink.rollCalls = UnmovedLog(sink.rollCalls, tryLock)
    val entries = listOf(LogEntry(Clock.System.now(), "kern.logger", LogLevel.INFO, "loading"))
    val _ = sink.writeBatch(entries, SinkConfig())
    state = AppendState.Deleted
    time += 1.seconds
    val _ = sink.writeBatch(entries, SinkConfig())
    refusal = FileError.Closed(sink.path)
    val _ = sink.writeBatch(entries, SinkConfig())
    refusal = null
    val _ = sink.writeBatch(entries, SinkConfig())
    val _ = sink.close()
}

/** [file], whose [append] writes nothing and fails with [refusal], and whose state is [shown] once it was looked up. */
private class UnwrittenFile(
    private val file: AppendFile,
    private val shown: () -> AppendState,
    private val refusal: () -> FileError?,
) : AppendFile by file {
    override fun append(bytes: ByteArray): EmptyResult<FileError> =
        refusal()?.let { Err(it) } ?: file.append(ByteArray(0))

    override fun state(): Result<AppendState, FileError> = file.state().map { shown() }

    // The file looks empty, and only a byte that is there is boxed, for which some JDKs load a class of their own.
    override fun lastByte(): Result<Byte?, FileError> = file.lastByte().map { it ?: '\n'.code.toByte() }

    // Linux has nothing to force to disk here and refuses to.
    override fun finish(): EmptyResult<FileError> {
        val _ = file.finish()
        return Ok(Unit)
    }
}

/** A log that is never empty, looked up as [calls] does and locked by [lock], and that no roll moves. */
private class UnmovedLog(
    private val calls: RollCalls,
    private val lock: () -> Result<FileLock, FileError>,
) : RollCalls by calls {
    private var isMoved = false

    override fun info(number: Int): Result<FileInfo, FileError> = calls.info(number).flatMap { found ->
        if (!isMoved || number != 0) return@flatMap Ok(found.copy(size = 1))
        isMoved = false
        Err(FileError.NotFound(Path(OWN_FILE)))
    }

    override fun files(): Result<NumberedFiles, FileError> = calls.files().map { Files(it) }

    private inner class Files(private val files: NumberedFiles) : NumberedFiles by files {
        override fun move(
            from: Int,
            to: Int,
        ): EmptyResult<FileError> {
            isMoved = true
            return Ok(Unit)
        }

        override fun tryLock(): Result<FileLock, FileError> = lock()
    }
}
