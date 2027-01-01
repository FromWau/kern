package com.fromwau.kern.logger

import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.atomicfu.atomic
import kotlinx.atomicfu.update

/**
 * Records the calls of the [SuspendingSink] it builds, each as the messages it was given. [onSend] runs in each call
 * and decides whether it fails; the first call is number one. [onClose] runs in each close.
 */
internal class SendRecorder(
    name: String = "remote",
    onFailure: SinkFailure = SinkFailure.Drop(Duration.ZERO),
    capacity: Int = 10_000,
    batch: Int = 256,
    gather: Duration = 1.minutes,
    val timeout: Duration = 10.seconds,
    private val onClose: () -> Unit = {},
    private val onSend: suspend (call: Int, entries: List<LogEntry>) -> SinkError? = { _, _ -> null },
) {
    private val begun = atomic(0)
    private val calls = atomic(emptyList<List<LogEntry>>())
    private val written = atomic(emptyList<List<LogEntry>>())

    /** Every call begun, those that failed or still run included. */
    val sent: List<List<LogEntry>>
        get() = calls.value

    val sentMessages: List<List<String>>
        get() = sent.map { call -> call.map { it.message } }

    /** What the calls that succeeded were given. */
    val landed: List<String>
        get() = written.value.flatten().map { it.message }

    private val closeCount = atomic(0)

    /** Closes begun. */
    val closes: Int
        get() = closeCount.value

    val sink: LogSink = Closing(
        SuspendingSink(name, onFailure, capacity, batch = batch, gather = gather, timeout = timeout) { entries, _ ->
            send(entries)
        } as SuspendingSink,
    )

    private inner class Closing(sending: SuspendingSink) : SuspendingSink by sending {
        override fun close(): EmptyResult<SinkError> {
            val _ = closeCount.incrementAndGet()
            onClose()
            return Ok(Unit)
        }
    }

    private suspend fun send(entries: List<LogEntry>): EmptyResult<SinkError> {
        calls.update { it.plusElement(entries) }
        onSend(begun.incrementAndGet(), entries)?.let { return Err(it) }
        written.update { it.plusElement(entries) }
        return Ok(Unit)
    }
}
