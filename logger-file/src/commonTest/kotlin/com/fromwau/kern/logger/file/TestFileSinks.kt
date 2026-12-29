package com.fromwau.kern.logger.file

import com.fromwau.kern.fs.AppendFile
import com.fromwau.kern.fs.FileError
import com.fromwau.kern.logger.ConfiguredSink
import com.fromwau.kern.logger.DropPolicy
import com.fromwau.kern.logger.InstalledSink
import com.fromwau.kern.logger.LogEntry
import com.fromwau.kern.logger.LogFormat
import com.fromwau.kern.logger.LogLevel
import com.fromwau.kern.logger.LogSink
import com.fromwau.kern.logger.Logger
import com.fromwau.kern.logger.LoggerConfig
import com.fromwau.kern.logger.SinkConfig
import com.fromwau.kern.logger.SinkFailure
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.test.support.io
import kotlinx.io.buffered
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.readString
import kotlin.time.Instant
import kotlin.time.TimeSource

internal val entry = LogEntry(Instant.parse("2026-08-11T12:34:56.789Z"), "app", LogLevel.INFO, "hello")

internal fun Path.readRaw(): String = SystemFileSystem
    .source(io)
    .buffered()
    .use { it.readString() }

internal fun Path.lines(): List<String> = readRaw().lines().filter { it.isNotEmpty() }

/** Each line's message, the part after the tag. */
internal fun Path.messages(): List<String> = lines().map { it.substringAfter(" - ") }

/** How many bytes [entry] takes as one line of a log file, measured in a probe file in [dir]. */
internal fun lineBytes(
    dir: Path,
    entry: LogEntry,
): Int {
    val probe = Path(dir, "probe")
    val sink = FileSink(probe)
    sink.write(entry, SinkConfig()).assertSuccess()
    sink.close().assertSuccess()
    return probe.readRaw().encodeToByteArray().size
}

/**
 * A logger with no sink, whose reports of its own failures are dropped rather than printed. Close it, rather than
 * removing its sinks, so nothing writes once a test has cleaned up.
 */
internal fun testLogger(): Logger = Logger().also { logger ->
    logger.configure { LoggerConfig(emptyList(), onReport = {}) }.assertSuccess()
}

/** Adds [sink] with [config] at the end of the configured list and returns its handle. */
internal fun Logger.addOrFail(sink: LogSink, config: SinkConfig = SinkConfig()): InstalledSink {
    configure { it.copy(sinks = it.sinks + ConfiguredSink(sink, config)) }.assertSuccess()
    return sinks.value.single { it.sink === sink }
}

/** Changes the settings [sink] is paired with. */
internal fun Logger.configureOrFail(sink: LogSink, transform: (SinkConfig) -> SinkConfig) {
    configure { config ->
        config.copy(sinks = config.sinks.map { if (it.sink === sink) it.copy(config = transform(it.config)) else it })
    }.assertSuccess()
}

/** What a [FileSink] on [path] does, with the clock and the calls it uses replaced, or its open call by [openFile]. */
internal fun testFileSink(
    path: Path,
    name: String = "file:$path",
    capacity: Int = 10_000,
    onFailure: SinkFailure = SinkFailure.Retry(),
    timeSource: TimeSource = TimeSource.Monotonic,
    rolling: Rolling? = null,
    calls: LogCalls = path.logCalls(),
    openFile: ((Path) -> Result<AppendFile, FileError>)? = null,
): FileAppender = FileAppender(
    path,
    LogFormat.TEXT,
    name,
    onFailure,
    capacity,
    DropPolicy.LeastSevere,
    rolling,
    timeSource,
    if (openFile == null) calls else calls.copy(open = { opened, _ -> openFile(opened) }),
)

/** An exception whose every description throws, as a broken `toString()` override does. */
internal class HostileException : Exception() {
    override val message: String
        get() = throw IllegalStateException("message")

    override fun toString(): String = throw IllegalStateException("toString")
}
