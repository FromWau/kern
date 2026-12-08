package com.fromwau.kern.exec.coroutines

import com.fromwau.kern.exec.Child
import com.fromwau.kern.exec.ChildEvent
import com.fromwau.kern.exec.ChildStream
import com.fromwau.kern.exec.Command
import com.fromwau.kern.exec.ExecError
import com.fromwau.kern.exec.Signal
import com.fromwau.kern.exec.Starter
import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Ok
import com.fromwau.kern.test.support.CountingDispatcher
import com.fromwau.kern.test.support.becomesTrue
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class DispatcherTest {
    private val script =
        listOf(ChildEvent.Output("hi\n", ChildStream.Stdout), ChildEvent.Exited(0), ChildEvent.OutputClosed)

    @Test
    fun `events and awaitExit read on the dispatcher they are given`() = runTest {
        val dispatcher = CountingDispatcher(StandardTestDispatcher(testScheduler))

        val events = Scripted(script).events(dispatcher).toList()
        val forEvents = dispatcher.dispatched
        val code = Scripted(script).awaitExit(dispatcher)

        assertEquals(script, events)
        assertEquals(Ok(0), code)
        // One read per event and the null after them; awaitExit reads up to the exit.
        assertEquals(listOf(4, 2), listOf(forEvents, dispatcher.dispatched - forEvents))
    }

    @Test
    fun `run starts and reads the child on the dispatcher it is given`() = runTest {
        val dispatcher = CountingDispatcher(StandardTestDispatcher(testScheduler))
        var startedOnIt = false
        val readsOnIt = mutableListOf<Boolean>()
        val starter = Starter {
            startedOnIt = dispatcher.isRunning
            Ok(Scripted(script) { readsOnIt += dispatcher.isRunning })
        }

        val finished = starter.run(Command(listOf("anything")), dispatcher = dispatcher)

        assertEquals(Ok(Finished(stdout = "hi\n", stderr = "", exitCode = 0)), finished)
        assertTrue(startedOnIt, "the start ran on the caller's thread")
        // One read per event and the null after them.
        assertEquals(listOf(true, true, true, true), readsOnIt)
    }

    @Test
    fun `a child that starts after run was cancelled is stopped`() = runTest {
        lateinit var running: Job
        val child = Scripted(script)
        val starter = Starter {
            running.cancel()
            Ok(child)
        }

        val dispatcher = StandardTestDispatcher(testScheduler)
        running = launch { val _ = starter.run(Command(listOf("anything")), dispatcher = dispatcher) }
        running.join()

        assertTrue(running.isCancelled)
        assertTrue(becomesTrue(2.seconds) { Signal.Terminate in child.stops }, "stops: ${child.stops}")
    }

    @Test
    fun `awaitStart starts the child on the dispatcher it is given`() = runTest {
        val dispatcher = CountingDispatcher(StandardTestDispatcher(testScheduler))
        val child = Scripted(script)
        var startedOnIt = false
        val starter = Starter {
            startedOnIt = dispatcher.isRunning
            Ok(child)
        }

        val started = starter.awaitStart(Command(listOf("anything")), dispatcher)

        assertEquals(Ok(child), started)
        assertTrue(startedOnIt, "the start ran on the caller's thread")
        assertEquals(emptyList(), child.stops)
    }

    @Test
    fun `a child that starts after awaitStart was cancelled is stopped`() = runTest {
        lateinit var running: Job
        val child = Scripted(script)
        val starter = Starter {
            running.cancel()
            Ok(child)
        }

        val dispatcher = StandardTestDispatcher(testScheduler)
        running = launch { val _ = starter.awaitStart(Command(listOf("anything")), dispatcher) }
        running.join()

        assertTrue(running.isCancelled)
        assertTrue(becomesTrue(2.seconds) { Signal.Terminate in child.stops }, "stops: ${child.stops}")
    }

    /** A child whose [next] hands out [events] without blocking, as a test's fake does, calling [onRead] first. */
    private class Scripted(events: List<ChildEvent>, private val onRead: () -> Unit = {}) : Child {
        private val left = ArrayDeque(events)
        val stops = mutableListOf<Signal>()
        override val pid: Int = 1

        override fun next(): ChildEvent? {
            onRead()
            return left.removeFirstOrNull()
        }

        override fun stop(signal: Signal): EmptyResult<ExecError> {
            stops += signal
            return Ok(Unit)
        }

        override fun detach() = Unit
    }
}
