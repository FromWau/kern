package com.fromwau.kern.logger

import com.fromwau.kern.test.support.eventually
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeSource
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest

class SinkBooksThreadedTest {
    /** Once [isHolding], holds up the next two updates of a flow, each until its gate is open. */
    private class HeldUp(private val recorder: HostRecorder = HostRecorder()) : SinkHost by recorder {
        private val holding = atomic(false)
        private val begun = atomic(0)
        val gates = List(2) { Gate() }

        var isHolding: Boolean by holding

        /** How many updates began since then. */
        val updates: Int
            get() = begun.value

        override fun <T> stepping(step: () -> T): T {
            if (isHolding) gates.getOrNull(begun.getAndIncrement())?.await()
            return step()
        }
    }

    @Test
    fun `a close is over only once the state shows it while another thread looks for news`() = runTest {
        val host = HeldUp()
        val queue = EntryQueue(capacity = 10, DropPolicy.LeastSevere)
        val books = SinkBooks(
            queue,
            onFailure = SinkFailure.Drop(),
            batch = 1,
            tellsGivenUp = false,
            sends = false,
            gather = Duration.ZERO,
            host,
            NoRoomMarks(IntArray(Severity.OFF + 1), IntArray(1), Severity.VERBOSE),
        )
        val deadline = TimeSource.Monotonic.markNow() + 200.milliseconds
        books.remove(deadline)
        val _ = assertIs<Todo.Close>(books.tell(Action.Ask))
        val close = books.close(TimeSource.Monotonic.markNow() + 1.minutes)
        // Lost, so that the step that lets go of the sink has the health to tell of too, before the state.
        val _ = queue.offer(testEntry("late"))

        eventually { deadline.hasPassedNow() }
        host.isHolding = true
        val watch = launch(Dispatchers.IO) {
            val _ = books.tell(Action.DeadlinePassed)
        }
        eventually { host.updates == 1 }
        val other = launch(Dispatchers.IO) { books.announce() }
        eventually { other.isCompleted || host.updates == 2 }
        // Of the two threads, the one that looks for news is to be held up, and only if it found any.
        if (other.isCompleted) host.gates[1].open()
        host.gates[0].open()
        close.wait.over.join()
        val shown = books.state.value
        host.gates[1].open()
        watch.join()
        other.join()

        assertEquals(SinkState.Done.Abandoned, shown)
    }
}
