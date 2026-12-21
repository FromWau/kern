package com.fromwau.kern.fs.coroutines

import com.fromwau.kern.path.OsString
import com.fromwau.kern.dirs.AppDirs
import com.fromwau.kern.fs.deleteRecursively
import com.fromwau.kern.fs.test.scratchDir
import com.fromwau.kern.fs.tryLock
import com.fromwau.kern.fs.writeText
import com.fromwau.kern.fs.writer
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.test.support.CountingDispatcher
import com.fromwau.kern.test.support.eventually
import kotlinx.atomicfu.locks.reentrantLock
import kotlinx.atomicfu.locks.withLock
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.CoroutineContext
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

// The dispatcher handed in runs on real threads, so these run on Dispatchers.Default in real time.
@OptIn(ExperimentalAtomicApi::class)
class DispatcherTest {
    private val dir = scratchDir()
    private val file = dir / "app.toml"
    private val dispatcher = CountingDispatcher()
    private val dirs = AppDirs(
        config = dir / "config",
        data = dir / "data",
        state = dir / "state",
        cache = dir / "cache",
        temp = dir / "tmp",
        runtime = null,
    )

    @AfterTest
    fun cleanUp() {
        dir.deleteRecursively().assertSuccess()
    }

    private fun inRealTime(block: suspend CoroutineScope.() -> Unit): TestResult = runTest {
        withContext(Dispatchers.Default) { withTimeout(10.seconds) { block() } }
    }

    private suspend fun runsOnCaller(): Boolean = currentCoroutineContext()[ContinuationInterceptor] !== dispatcher

    @Test
    fun `changes looks the file up on the dispatcher it is given`() = inRealTime {
        file.writeText("a").assertSuccess()

        val first = file.changes(Watch.Poll(), dispatcher).first()

        assertIs<Result.Success<*>>(first)
        assertTrue(dispatcher.dispatched > 0, "no lookup ran on the dispatcher")
    }

    @Test
    fun `changes opens waits on and closes its watch on the dispatcher it is given`() = inRealTime {
        file.writeText("a").assertSuccess()
        val waker = OnceChanged()
        val openedThere = mutableListOf<Boolean>()

        val answers = file.changes(
            Watch.System(),
            dispatcher,
            openWaker = { _, _ ->
                openedThere += dispatcher.isRunning
                waker
            },
        ).take(2).toList()

        assertEquals(2, answers.size)
        assertEquals(listOf(true), openedThere)
        assertTrue(waker.waitedOn.all { it === dispatcher }, "a wait was handed ${waker.waitedOn}")
        assertEquals(true, waker.closedThere)
    }

    @Test
    fun `the system watch waits on the dispatcher it is given`() = inRealTime {
        val waker = openFolderWaker(mapOf(dir to setOf(OsString("app.toml")))) as? FolderWaker ?: return@inRealTime
        waker.use { it.next(dispatcher) }

        assertTrue(dispatcher.dispatched > 0, "the wait did not run on the dispatcher")
    }

    @Test
    fun `textChanges reads on the dispatcher it is given under a read on a timer`() = inRealTime {
        file.writeText("a").assertSuccess()
        val read = file.textChanges(maxBytes = 1024, watch = TextWatch.Read(1.seconds), dispatcher = dispatcher)

        val first = read.first()

        assertEquals(Ok("a"), first)
        assertTrue(dispatcher.dispatched > 0, "the read did not run on the dispatcher")
    }

    @Test
    fun `textChanges reads on the dispatcher it is given under a watch`() = inRealTime {
        file.writeText("a").assertSuccess()

        val first = file.textChanges(maxBytes = 1024, watch = Watch.Poll(), dispatcher = dispatcher).first()

        assertEquals(Ok("a"), first)
        assertTrue(dispatcher.dispatched > 0, "the read did not run on the dispatcher")
    }

    @Test
    fun `every view of a FileWatcher works on the dispatcher it is built with`() = inRealTime {
        file.writeText("a").assertSuccess()
        val watcher = FileWatcher(file, Watch.Poll(), dispatcher)

        val counts = listOf(
            suspend { watcher.changes.first() },
            suspend { watcher.metadata.first() },
            suspend { watcher.text(maxBytes = 1024).first() },
        ).map { view ->
            val before = dispatcher.dispatched
            val _ = view()
            dispatcher.dispatched - before
        }

        assertTrue(counts.all { it > 0 }, "tasks on the dispatcher by view: $counts")
    }

    @Test
    fun `awaitLock on a path locks and releases on the dispatcher it is given and runs the block on the caller`() =
        inRealTime {
            assertLockedThere { block -> (dir / ".app.lock").awaitLock(dispatcher = dispatcher) { block() } }
        }

    @Test
    fun `awaitLock on a writer locks and releases on the dispatcher it is given and runs the block on the caller`() =
        inRealTime {
            dir.writer().assertSuccess().use { writer ->
                assertLockedThere { block -> writer.awaitLock(".app.lock", dispatcher = dispatcher) { block() } }
            }
        }

    @Test
    fun `awaitSingleInstance takes and releases on the dispatcher it is given and runs the block on the caller`() =
        inRealTime {
            assertLockedThere { block -> dirs.awaitSingleInstance("app", dispatcher = dispatcher) { block() } }
        }

    @Test
    fun `awaitSingleInstance for a key takes and releases on the dispatcher it is given`() = inRealTime {
        assertLockedThere { block -> dirs.awaitSingleInstance(dir / "out", dispatcher = dispatcher) { block() } }
    }

    /** Runs [locked] with a block that notes what ran on [dispatcher] before it, and checks what ran there after. */
    private suspend fun assertLockedThere(
        locked: suspend (block: suspend () -> String) -> Result<String, *>,
    ) {
        var before = -1
        var onCaller = false

        val got = locked {
            before = dispatcher.dispatched
            onCaller = runsOnCaller()
            "ran"
        }

        assertEquals(Ok("ran"), got)
        assertTrue(before > 0, "the lock was not taken on the dispatcher")
        assertTrue(onCaller, "the block ran on the dispatcher")
        assertTrue(dispatcher.dispatched > before, "the lock was not released on the dispatcher")
    }

    /** A watch that tells of one change, then waits until it is closed, noting the dispatchers it was handed. */
    private inner class OnceChanged : FolderWaker {
        val waitedOn = mutableListOf<CoroutineDispatcher>()
        var closedThere: Boolean? = null
        var closed = false

        override suspend fun next(dispatcher: CoroutineDispatcher): Wake {
            waitedOn += dispatcher
            if (waitedOn.size > 1) awaitCancellation()
            return Wake.Changed
        }

        override fun close() {
            closedThere = dispatcher.isRunning
            closed = true
        }
    }

    @Test
    fun `a watch opened as its collector is cancelled is closed`() = inRealTime {
        val opening = CompletableDeferred<Unit>()
        val cancelled = AtomicBoolean(false)
        val waker = OnceChanged()
        val collector = launch {
            file.changes(
                Watch.System(),
                dispatcher,
                openWaker = { _, _ ->
                    opening.complete(Unit)
                    while (!cancelled.load()) {
                        // the collector is cancelled while its watch opens
                    }
                    waker
                },
            ).collect {}
        }
        opening.await()

        collector.cancel()
        cancelled.store(true)
        collector.join()

        assertTrue(waker.closed)
    }

    @Test
    fun `a lock taken as its caller is cancelled is released without running the block`() = inRealTime {
        val gate = Gate()
        val lockFile = dir / ".app.lock"
        val ran = AtomicBoolean(false)
        val caller = launch { val _ = lockFile.awaitLock(dispatcher = gate) { ran.store(true) } }
        eventually { gate.holds > 0 }

        caller.cancel()
        gate.open()
        caller.join()

        assertFalse(ran.load(), "the cancelled caller's block ran")
        lockFile.tryLock().assertSuccess().close()
    }

    /** Holds every task handed to it until [open], then runs them and every later one on [Dispatchers.Default]. */
    private class Gate : CoroutineDispatcher() {
        private val lock = reentrantLock()
        private var isOpen = false
        private val held = mutableListOf<Pair<CoroutineContext, Runnable>>()

        val holds: Int get() = lock.withLock { held.size }

        override fun dispatch(
            context: CoroutineContext,
            block: Runnable,
        ) {
            val now = lock.withLock { isOpen.also { if (!it) held += context to block } }
            if (now) Dispatchers.Default.dispatch(context, block)
        }

        fun open() {
            val waiting = lock.withLock {
                isOpen = true
                held.toList().also { held.clear() }
            }
            waiting.forEach { (context, block) -> Dispatchers.Default.dispatch(context, block) }
        }
    }
}
