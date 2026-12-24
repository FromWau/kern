package com.fromwau.kern.logger.slf4j

import com.fromwau.kern.logger.ConfiguredSink
import com.fromwau.kern.logger.Log
import com.fromwau.kern.logger.LogEntry
import com.fromwau.kern.logger.LogLevel
import com.fromwau.kern.logger.LoggerConfig
import com.fromwau.kern.logger.SinkConfig
import com.fromwau.kern.logger.reportFailuresTo
import com.fromwau.kern.logger.test.TestSink
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.text.InternalKernApi
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.util.concurrent.CopyOnWriteArrayList

/** Makes a sink the only one of the global `Log`, which SLF4J logs to. */
internal fun onlySink(
    level: LogLevel = LogLevel.VERBOSE,
    tags: Map<String, LogLevel> = emptyMap(),
): TestSink = TestSink().also { sink ->
    Log.configure { LoggerConfig(listOf(ConfiguredSink(sink, SinkConfig(level, tags = tags)))) }.assertSuccess()
}

internal fun removeSinks() {
    Log.configure { LoggerConfig(emptyList()) }.assertSuccess()
}

/** Every entry logged so far. */
internal fun TestSink.written(): List<LogEntry> {
    Log.flush().assertSuccess()
    return received
}

/** The fields the call and its `MDC` gave the entry, without the name of the thread that ran the test. */
internal val LogEntry.ownFields: Map<String, Any?>
    get() = fields - "thread"

/** What [block] prints to standard error, kept out of the test's output. */
internal fun printedToStderr(block: () -> Unit): String {
    val real = System.err
    val printed = ByteArrayOutputStream()
    System.setErr(PrintStream(printed, true))
    try {
        block()
    } finally {
        System.setErr(real)
    }
    return printed.toString()
}

/** What the global `Log` reports of its own failures in [block], which else goes to standard error. */
@OptIn(InternalKernApi::class)
internal fun reportsOf(block: () -> Unit): List<String> {
    val reports = CopyOnWriteArrayList<String>()
    Log.reportFailuresTo { reports += it }
    try {
        block()
    } finally {
        Log.reportFailuresTo { System.err.println(it) }
    }
    return reports
}
