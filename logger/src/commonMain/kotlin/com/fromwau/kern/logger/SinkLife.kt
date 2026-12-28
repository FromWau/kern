package com.fromwau.kern.logger

import com.fromwau.kern.result.EmptyResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * One thing the worker does with a sink, known by its identity. It may take several calls into the sink, each a [step]
 * with a time of its own: both are guarded by the sink's lifeLock.
 */
internal class SinkCall(
    step: Step,
    private val clock: TimeSource,
) {
    var step: Step = step
        private set

    var started: TimeMark = clock.markNow()
        private set

    fun goOnWith(next: Step) {
        step = next
        started = clock.markNow()
    }

    enum class Step(val text: String) {
        WAIT("wait for an earlier call into it"),
        TRANSFORM("transform"),
        WRITE("write"),
        SEND("send"),
        CLOSE("close"),
    }
}

/**
 * Where an [InstalledSink] is in its life, in full: what [InstalledSink.state] shows, which removal it is in and the
 * call it runs. Guarded by the sink's lifeLock, so a reader never sees half of a change.
 */
internal sealed interface Life {
    /** The worker may call the sink: [call] is the one running, or null between calls. */
    sealed interface Running : Life {
        val call: SinkCall?

        /** In the logger's config. */
        data class Active(override val call: SinkCall?) : Running

        /**
         * Removed as the [removal]th removal of this handle: a write still failing past [deadline] gives up, and once
         * no log call may send to the sink any more and the queue is empty, the worker closes it. Once one
         * [hasGivenUp], every entry behind it is dropped without a call.
         */
        data class Draining(
            val removal: Long,
            val deadline: TimeMark,
            override val call: SinkCall?,
            val hasGivenUp: Boolean = false,
        ) : Running
    }

    /** The worker decided its close ends the removal, so a config adding the sink back takes a new handle. */
    data object ClosingForGood : Life

    /** Removed for good; the sink takes no further entries. */
    sealed interface Done : Life {
        /** Closed by the worker, which failed with [failure], if anything. */
        class Closed(val failure: SinkError?) : Done

        /** Let go of while one call ran too long. */
        data object Abandoned : Done
    }
}

internal fun Life.Running.withCall(call: SinkCall?): Life.Running = when (this) {
    is Life.Running.Active -> copy(call = call)
    is Life.Running.Draining -> copy(call = call)
}

/** What [InstalledSink.state] shows of [life]: a sink closing for good is still Draining until it is Closed. */
internal fun shown(life: Life): SinkState = when (life) {
    is Life.Running.Active -> SinkState.Active
    is Life.Running.Draining, Life.ClosingForGood -> SinkState.Draining
    is Life.Done.Closed -> SinkState.Done.Closed
    Life.Done.Abandoned -> SinkState.Done.Abandoned
}

/** How a close that a sink's worker was asked for ended. */
internal sealed interface CloseOutcome {
    class Closed(val result: EmptyResult<SinkError>) : CloseOutcome

    /** The sink was let go of, and is closed once the call it hangs in returns. */
    data object Abandoned : CloseOutcome
}

/**
 * A close asked of a sink's worker, shared by all who ask before the worker makes it.
 *
 * @param once not again if nothing was written since the last; false once one of them asks for more.
 * @param callers the sinks from inside whose calls it was asked, which a close from inside this one must not ask again:
 *   sinks that each close the logger would otherwise close each other forever.
 * @param deadline when the time of the last of them is over.
 * @param outcome how the close ended, null until it has.
 */
internal class CloseRequest(
    val once: Boolean,
    val callers: Set<InstalledSink>,
    val deadline: TimeMark,
    val outcome: MutableStateFlow<CloseOutcome?> = MutableStateFlow(null),
) {
    /** This request with one more who asks, answered along with it. */
    fun joinedBy(
        once: Boolean,
        callers: List<InstalledSink>,
        deadline: TimeMark,
    ) = CloseRequest(
        this.once && once,
        this.callers + callers,
        if (this.deadline.isBefore(deadline)) deadline else this.deadline,
        outcome,
    )
}

/** The entry written to stand for [gap]. */
internal class GapEntry(val gap: Gap, val entry: LogEntry)
