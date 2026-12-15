package com.fromwau.kern.exec

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.OsString
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.time.Duration.Companion.seconds

class ChildEventsTest {
    private val failed = ChildEvent.Failed(ExecError.StdinFailed(SystemCause.InputOutput, 5))
    private val startFailure = Err(ExecError.StartFailed(listOf("x").map(::OsString), SystemCause.Other, errno = null))
    private val calls = FakeChildCalls()

    @Test
    fun `next gives null after Failed without waiting for the child`() {
        val events = ChildEvents(wake = -1, calls)
        events.post(failed)
        events.post(ChildEvent.Exited(0))
        assertEquals(listOf(failed, null), events.nextTwice())
    }

    @Test
    fun `an event posted after the end is dropped`() {
        val events = ChildEvents(wake = -1, calls)
        events.post(ChildEvent.Exited(0))
        events.end()
        events.post(failed)
        assertEquals(listOf(ChildEvent.Exited(0), null), events.nextTwice())
    }

    @Test
    fun `stop still signals the child after Failed`() {
        val events = ChildEvents(wake = -1, calls)
        events.post(failed)

        assertEquals(Ok(Unit), events.stop(42, Signal.Kill))
        assertEquals(listOf<FakeCall>(FakeCall.Kill(-42, Signal.Kill.number)), calls.calls)
    }

    @Test
    fun `stop sends nothing after release`() {
        val events = ChildEvents(wake = -1, calls)
        events.release()

        assertEquals(Ok(Unit), events.stop(42, Signal.Kill))
        assertEquals(emptyList(), calls.calls)
    }

    @Test
    fun `a start failure after the start keeps the start`() {
        val events = ChildEvents(wake = -1, calls)
        events.started(42)
        events.startFailed(startFailure)
        assertEquals(Ok(42), events.awaitStart())
    }

    @Test
    fun `a second end closes nothing`() {
        val events = ChildEvents(wake = 9, calls)
        events.end()
        events.end()
        events.startFailed(startFailure)

        assertEquals(listOf<FakeCall>(FakeCall.Close(9)), calls.calls)
    }

    @Test
    fun `a crash on the reader thread is rethrown unchanged from next and nothing is queued after it`() {
        val events = ChildEvents(wake = -1, calls)
        val bug = IllegalStateException("a bug in kern, reported on purpose by this test")
        events.post(ChildEvent.Exited(0))
        events.crashed(bug)
        events.post(failed)

        assertSame(bug, assertFails { events.next() })
    }

    @Test
    fun `a crash before the start answered is rethrown unchanged from awaitStart`() {
        val events = ChildEvents(wake = -1, calls)
        val bug = IllegalStateException("a bug in kern, reported on purpose by this test")
        events.crashed(bug)
        events.end()

        assertSame(bug, assertFails { events.awaitStart() })
    }

    /** Two calls of next on another thread, ended after 2 s if they block so the test fails instead of hanging. */
    private fun ChildEvents.nextTwice(): List<ChildEvent?> {
        val result = inBackground { listOf(next(), next()) }(2.seconds)
        if (result == null) end()
        return assertNotNull(result, "next() blocked")
    }
}
