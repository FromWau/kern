package sift

import com.fromwau.kern.logger.*
import com.fromwau.kern.logger.file.FileSink
import com.fromwau.kern.path.Path
import com.fromwau.kern.process.*
import com.fromwau.kern.result.*
import com.fromwau.kern.terminal.*
import kotlinx.coroutines.*
import kotlinx.io.IOException
import kotlinx.io.files.SystemFileSystem
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.incrementAndFetch
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import sift.scan.*

private const val FILE = "log file"
private val log = Log.tag("sift")

/** One short line for the person. A LogFormat of one's own is never coloured by the sink, so it colours itself. */
fun personFormat(ansi: Boolean) = LogFormat { entry ->
    val style = when (entry.level) {
        LogLevel.WTF, LogLevel.ERROR -> red
        LogLevel.WARN -> yellow
        LogLevel.INFO -> plain
        else -> dim
    }
    val fields = entry.fields.entries.joinToString("") { (val key, val value) -> " $key=$value" }
    style("sift: ${entry.message}$fields".escapeControls()).render(ansi)
}

fun configureLog(options: Options, terminal: Terminal): Result<Unit, ConfigError> = Log.configure {
    val person = ConfiguredSink(
        StderrSink(format = personFormat(terminal.errAnsi), drop = DropPolicy.Wait(1.seconds)),
        SinkConfig(options.level, tags = options.only),
    )
    val file = options.logFile?.let {
        ConfiguredSink(
            FileSink(Path(it), name = FILE, onFailure = SinkFailure.Drop(), drop = DropPolicy.Wait(10.seconds)),
            SinkConfig(LogLevel.VERBOSE),
        )
    }
    LoggerConfig(listOfNotNull(person, file))
}

fun ScanError.words(): String = when (this) {
    is ScanError.NoSuchPath -> "$path: no such file or folder"
    is ScanError.UnreadableFolder -> "$path: cannot read this folder"
    is ScanError.UnreadableFile -> "$path: cannot read this file"
}

/** Logs a problem once: the words go to the person, the typed error and its cause to the file. */
fun logProblem(log: TaggedLogger, error: ScanError) = log.w(error) { error.words() }

fun runTool(args: List<String>) {
    val terminal = defaultTerminal()
    handleWriteSignals().onError { terminal.err("sift: a closed pipe ends this program: $it\n") }
    val parsed = parse(args)
    // Asked here, since the sink opens its file late and reports a failure in a line of its own that cannot be worded.
    val refused = parsed.logFile?.let(::cannotWrite)
    val options = if (refused == null) parsed else parsed.copy(logFile = null)
    configureLog(options, terminal).onError { error ->
        val why = if (error is ConfigError.Invalid) error.reason else "$error"
        terminal.err("sift: bad --log-only: $why\n".escapeControls(keepLayout = true))
        exit(2)
    }
    if (refused != null) log.w { "${parsed.logFile}: cannot write this log file, going on without it ($refused)" }
    val code = try {
        when (val error = options.error) {
            null -> work(options, terminal)
            else -> {
                log.e(error) { error.words() }
                2
            }
        }
    } catch (e: Throwable) {
        log.e(e) { "unexpected error, please report it: ${e.message}" }
        70
    }
    finish(terminal, if (refused != null) maxOf(code, 1) else code)
}

private fun cannotWrite(file: String): String? = try {
    SystemFileSystem.sink(kotlinx.io.files.Path(file), append = true).close()
    null
} catch (e: IOException) {
    e.message ?: "unknown reason"
}

private fun work(options: Options, terminal: Terminal): Int = runBlocking {
    val started = TimeSource.Monotonic.markNow()
    val scan = launch(Dispatchers.Default, start = CoroutineStart.LAZY) { scanAll(options, terminal) }
    onShutdownRequest { request ->
        log.w { "stopped by $request" }
        scan.cancel()
        runBlocking { withTimeoutOrNull(1.seconds) { scan.join() } }
        closeLog(terminal)
    }.onError { log.w(it) { "Ctrl+C will lose log lines" } }
    scan.join()
    log.d("ms" to started.elapsedNow().inWholeMilliseconds) { "done" }
    exitCode
}

private var exitCode = 0

@OptIn(ExperimentalAtomicApi::class)
private suspend fun scanAll(options: Options, terminal: Terminal) {
    val files = AtomicInt(0)
    val problems = AtomicInt(0)
    if (options.crash) error("boom\nsecond line \u001b[31mred")
    try {
        coroutineScope {
            Scanner().scan(options.dir!!) { result ->
                result.onSuccess {
                    files.incrementAndFetch()
                    terminal.out("${it.lines}\t${it.path.shellQuoted()}\n")
                    if (terminal.writeResult(Stream.Out).isError()) cancel()
                }.onError {
                    problems.incrementAndFetch()
                    logProblem(log, it)
                }
            }
        }
    } finally {
        log.i("files" to files.load(), "problems" to problems.load()) { "finished" }
    }
    exitCode = if (problems.load() > 0) 1 else 0
}

/** The file first and for longer, then the terminal, which may be stopped by Ctrl+S. */
private fun closeLog(terminal: Terminal): Closed {
    val sinks = Log.sinks.value
    val file = sinks.firstOrNull { it.name == FILE }?.close(5.seconds)
    val stuck = Log.close(300.milliseconds).errorOrNull()
        ?.errors?.get("stderr").orEmpty().any { it is SinkError.TimedOut }
    file?.onError { if (!stuck) terminal.err("sift: the log file is not complete: ${it.errors[FILE]}\n") }
    return Closed(complete = file?.isError() != true, stuck = stuck)
}

private data class Closed(val complete: Boolean, val stuck: Boolean)

private fun finish(terminal: Terminal, code: Int): Nothing {
    val out = terminal.writeResult(Stream.Out)
    out.onError { log.d { "standard output is closed: $it" } }
    (val complete, val stuck) = closeLog(terminal)
    val error = out.errorOrNull()
    if (error is WriteError.BrokenPipe) {
        val _ = endByBrokenPipe()
        exit(BROKEN_PIPE_EXIT)
    }
    val status = if (error != null || !complete) maxOf(code, 1) else code
    if (stuck) trials.exitNow(status) // on native a plain exit waits for the stuck write to standard error
    exit(status)
}
