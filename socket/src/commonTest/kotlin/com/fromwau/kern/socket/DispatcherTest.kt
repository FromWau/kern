package com.fromwau.kern.socket

import com.fromwau.kern.fs.deleteRecursively
import com.fromwau.kern.fs.exists
import com.fromwau.kern.fs.test.scratchDir
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.test.support.CountingDispatcher
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.CoroutineContext
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** Where connect and listen make their system calls, and what they make when the caller is cancelled meanwhile. */
class DispatcherTest {
    private val scratch = scratchDir()
    private val path = Path(scratch, "server")
    private val opened = mutableListOf<AutoCloseable>()

    @AfterTest
    fun tearDown() {
        opened.forEach { it.close() }
        scratch.deleteRecursively().assertSuccess()
    }

    @Test
    fun `connect runs on the dispatcher it is given`() = runBlocking<Unit> {
        UnixSocketServer.listen(path).assertSuccess().also(opened::add)
        val io = CountingDispatcher()

        UnixSocket.connect(path, io).assertSuccess().also(opened::add)

        assertEquals(1, io.dispatched)
    }

    @Test
    fun `listen runs on the dispatcher it is given`() = runBlocking<Unit> {
        val io = CountingDispatcher()

        UnixSocketServer.listen(path, io).assertSuccess().also(opened::add)

        assertEquals(1, io.dispatched)
    }

    @Test
    fun `listenPrivately makes its folders and listens on the dispatcher it is given`() = runBlocking<Unit> {
        val io = CountingDispatcher()

        UnixSocketServer.listenPrivately(Path(scratch, "runtime", "server"), io).assertSuccess().also(opened::add)

        // Once for the folders, once for the listen.
        assertEquals(2, io.dispatched)
    }

    @Test
    fun `a connect whose caller is cancelled as it ends closes the socket it made`() = runBlocking<Unit> {
        val server = UnixSocketServer.listen(path).assertSuccess().also(opened::add)
        val accepted = async { server.accept() }

        val connecting = cancelledAsItEnds { io -> UnixSocket.connect(path, io).also { it.assertSuccess() } }
        val peer = withTimeout(SETTLE) { accepted.await() }.assertSuccess().also(opened::add)

        assertTrue(connecting.isCancelled)
        assertEquals(Err(SocketError.Closed), withTimeoutOrNull(SETTLE) { peer.readLine() })
    }

    @Test
    fun `a listen whose caller is cancelled as it ends closes the server it made`() = runBlocking<Unit> {
        val listening = cancelledAsItEnds { io -> UnixSocketServer.listen(path, io).also { it.assertSuccess() } }

        assertTrue(listening.isCancelled)
        assertFalse(path.exists())
    }

    /**
     * Runs [work] in a coroutine of its own, cancelled after [work]'s blocking part ended and before the coroutine
     * took its answer, which is the moment `withContext` drops an answer. [work] runs its blocking part on the
     * dispatcher it is handed.
     */
    private suspend fun cancelledAsItEnds(work: suspend (CoroutineDispatcher) -> Unit): Job {
        val caller = Stepped()
        // Held until the caller has suspended: a blocking part that ends first hands its answer back without a dispatch.
        val blocking = Stepped()
        val job = CoroutineScope(caller).launch { work(blocking) }
        // Starts the work, which leaves for the dispatcher of its blocking part.
        caller.runNext()
        blocking.runNext()
        val answer = caller.next()
        job.cancel()
        answer.run()
        return job
    }

    /** Holds what is dispatched to it until the test takes it. */
    private class Stepped : CoroutineDispatcher() {
        private val queue = Channel<Runnable>(Channel.UNLIMITED)

        override fun dispatch(
            context: CoroutineContext,
            block: Runnable,
        ) {
            val _ = queue.trySend(block)
        }

        suspend fun next(): Runnable = withTimeout(SETTLE) { queue.receive() }

        suspend fun runNext() = next().run()
    }

    private companion object {
        val SETTLE = 5.seconds
    }
}
