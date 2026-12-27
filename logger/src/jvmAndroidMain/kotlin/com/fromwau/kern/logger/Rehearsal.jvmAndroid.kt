@file:OptIn(ExperimentalAtomicApi::class)

package com.fromwau.kern.logger

import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.errorOrNull
import com.fromwau.kern.terminal.Stream
import com.fromwau.kern.terminal.defaultTerminal
import com.fromwau.kern.terminal.withAnsi
import java.io.FileDescriptor
import java.io.SyncFailedException
import java.nio.CharBuffer
import java.nio.charset.Charset
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Loads what a logger and its built-in sinks need, by using all of it once where nobody sees it: a class that first
 * loads on a full heap or stack can stay broken for good.
 */
internal fun useEverythingOnce() {
    val unseen = Logger()
    unseen.report.store { val _ = failureLines(it) }
    val sinks = listOf(
        Refusing("plain", SinkFailure.Drop(Duration.ZERO)),
        Refusing("retrying", SinkFailure.Retry(1.milliseconds, atMost = 2.milliseconds)),
    )
    val suspending = SuspendingSink("suspending", gather = Duration.ZERO) { _, _ -> Ok(Unit) }
    val _ = unseen.configure { LoggerConfig((sinks + suspending).map(::ConfiguredSink)) }
    val log = unseen.tag("unseen")
    log.i("field" to 1) { "unseen" }
    log.e(IllegalStateException()) { error("unseen") }
    val _ = unseen.flush(1.seconds)
    sinks.forEach { it.isRefusing.store(true) }
    log.i { "unseen" }
    val _ = unseen.flush(1.seconds)
    log.i { "unseen" }
    // As a flush or close without room answers, whose classes would otherwise first load there.
    val _ = unseen.flushedNothing()
    val _ = unseen.closedNothing()
    val _ = pendingByName(listOf(Named("unseen", Pending.GaveUp(1, SinkError.ClosedAlready))))
    sinks.forEach { it.isRefusing.store(false) }
    unseen.mend()
    val _ = unseen.configure { config -> config.copy(sinks = config.sinks.drop(1), onReport = {}) }
    log.e(IllegalStateException()) { error("unseen") }
    val _ = LoggerReport.SinkFailed("unseen", SinkError.ClosedAlready, "unseen")
    val _ = LoggerReport.SinkTrouble("unseen", SinkError.ClosedAlready, "unseen")
    val _ = LoggerReport.FieldsLeftOut("unseen", "unseen")
    val losses = listOf(
        LoggerReport.Loss.QueueFull(0),
        LoggerReport.Loss.CloseTimedOut(0),
        LoggerReport.Loss.Abandoned(0),
        LoggerReport.Loss.LogCallFailed(0, null),
        LoggerReport.Loss.LostBySink(0),
        LoggerReport.Loss.NotWritten(SinkError.ClosedAlready),
    )
    losses.forEach { loss ->
        unseen.reportFirstDrop("unseen $loss") { LossReport(loss, "unseen") }
    }
    runBlocking {
        val _ = unseen.awaitFlushed(1.seconds)
        val _ = unseen.awaitClosed(1.seconds)
    }
    val _ = unseen.close(1.seconds)
    val _ = unseen.configure { LoggerConfig(emptyList()) }
    runBlocking { val _ = withTimeoutOrNull(1.seconds) { unseen.draining.first { it.isEmpty() } } }
    // A wait that is cut short. Whether one above was depends on how far each worker had come.
    runBlocking { val _ = withTimeoutOrNull(1.milliseconds) { awaitCancellation() } }
    // What a full queue, a transform that throws and the making of Log need.
    val _ = listOf(Offered.Outcome.Dropped, Offered.Outcome.DroppedFirst, Offered.Outcome.DroppedAtEnd)
    val _ = ThrowSource.TRANSFORM
    val _ = MakingLog.made
    val _ = UnownedReport.to
    val _ = JsonFormat
    // As the coroutine library prints a context to say which dispatcher threw.
    val _ = "${CoroutineName("unseen") + Dispatchers.Default}"
    renderSample()
    val terminal = defaultTerminal().let { it.withAnsi(out = it.ansi, err = it.errAnsi) }
    for (stream in Stream.entries) {
        if (stream == Stream.Out) terminal.out("") else terminal.err("")
        val _ = terminal.writeResult(stream).errorOrNull()
    }
    LogLevel.entries.forEach { val _ = consoleLine(it.style("unseen")).render(ansi = true) }
    // What println needs, which the JDK also uses to print an uncaught failure, such as one of a full heap.
    val _ = Charset.defaultCharset().newEncoder().encode(CharBuffer.wrap("unseen".toCharArray()))
    // The class each write of JDK 25's own System.out goes through. This file is none, so nothing is written.
    try {
        FileDescriptor().sync()
    } catch (_: SyncFailedException) {
    }
}

/** A sink that writes nothing, and fails while [isRefusing]. */
private class Refusing(
    override val name: String,
    override val onFailure: SinkFailure,
) : LogSink {
    val isRefusing = AtomicBoolean(false)

    override fun write(
        entry: LogEntry,
        config: SinkConfig,
    ): EmptyResult<SinkError> = if (isRefusing.load()) Err(SinkError.ClosedAlready) else Ok(Unit)
}
