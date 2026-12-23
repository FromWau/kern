package com.fromwau.kern.socket

import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.getOrElse
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.reentrantLock
import kotlinx.atomicfu.locks.synchronized
import kotlinx.atomicfu.locks.withLock
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/** One epoll and the thread reading it, open from the first registration until the last one is forgotten. */
internal class SharedPoller(private val calls: PollerCalls) {
    // A blocking lock, not a Mutex: registrations come and go outside any coroutine. Held only around calls that
    // never wait, so the thread takes it between waits.
    private val lock = reentrantLock()
    private var current: Instance? = null
    private var lastId = WAKE_ID

    /** The readiness of [fd], which the caller [Readiness.forget]s before closing [fd]. */
    fun register(fd: Int): Result<Readiness, SocketError.Failed> = lock.withLock {
        val instance = current ?: open().getOrElse { return Err(it) }
        val readiness = Readiness(instance, fd, ++lastId)
        instance.watched[readiness.id] = readiness
        Ok(readiness)
    }

    private fun open(): Result<Instance, SocketError.Failed> {
        val fds = calls.openPoller().getOrElse { return Err(it) }
        val instance = Instance(fds)
        instance.thread = calls.startThread(POLLER_THREAD_NAME, instance::run).getOrElse {
            calls.close(fds)
            return Err(it)
        }
        current = instance
        return Ok(instance)
    }

    /** One epoll and the thread reading it; every field is guarded by [lock]. */
    inner class Instance(val fds: PollerFds) {
        val watched = mutableMapOf<Long, Readiness>()
        lateinit var thread: PollerThread
        private var stopping = false

        // Set where the last registration was forgotten on this thread, which cannot wait for itself to end.
        private var closeOnExit = false

        fun run() {
            while (true) {
                when (val events = calls.await(fds.epoll)) {
                    is Result.Success -> {
                        val ready = lock.withLock {
                            if (stopping) return end()
                            events.value.mapNotNull { event -> watched[event.id]?.let { Ready(it, event) } }
                        }
                        ready.forEach { (val readiness, val event) -> readiness.fire(event) }
                    }

                    is Result.Error -> {
                        val stranded = lock.withLock {
                            if (stopping) return end()
                            // The next registration opens a new epoll.
                            if (current === this) current = null
                            watched.values.toList()
                        }
                        return stranded.forEach { it.fail(events.error) }
                    }
                }
            }
        }

        /** Ends the thread's loop; called holding [lock]. */
        private fun end() {
            if (closeOnExit) calls.close(fds)
        }

        fun leave(readiness: Readiness) {
            val onThread = lock.withLock {
                watched -= readiness.id
                if (watched.isNotEmpty() || stopping) return
                stopping = true
                closeOnExit = thread.isCurrent
                if (current === this) current = null
                closeOnExit
            }
            calls.wake(fds)
            // Nobody joins a thread that ends itself, so the system frees it once it is done.
            if (onThread) return thread.detach()
            // Closed here rather than by the thread, so the descriptors are gone when the last close returns.
            thread.join()
            calls.close(fds)
        }
    }

    /** Who waits on one descriptor to be readable or writable: one reader and one writer at most. */
    inner class Readiness(
        private val instance: Instance,
        private val fd: Int,
        val id: Long,
    ) {
        // Guards everything below; held only around calls that never wait.
        private val guard = SynchronizedObject()
        private var reader: CancellableContinuation<EmptyResult<SocketError>>? = null
        private var writer: CancellableContinuation<EmptyResult<SocketError>>? = null
        private var added = false
        private var forgotten = false
        private var failure: SocketError.Failed? = null

        suspend fun awaitReadable(): EmptyResult<SocketError> = await(reading = true)

        suspend fun awaitWritable(): EmptyResult<SocketError> = await(reading = false)

        /** Stops watching the descriptor, which has to come before closing it, whose number may then be reused. */
        fun forget() {
            synchronized(guard) {
                if (forgotten) return
                forgotten = true
                if (added && failure == null) calls.disarm(instance.fds.epoll, fd)
            }
            instance.leave(this)
        }

        private suspend fun await(reading: Boolean): EmptyResult<SocketError> = suspendCancellableCoroutine { waiter ->
            val refusal = synchronized(guard) {
                failure?.let { return@synchronized Err(it) }
                if (reading) reader = waiter else writer = waiter
                arm().also { if (it is Result.Error) forgetWaiter(waiter) }
            }
            if (refusal is Result.Error) {
                waiter.resume(refusal)
                return@suspendCancellableCoroutine
            }
            waiter.invokeOnCancellation { synchronized(guard) { forgetWaiter(waiter) } }
        }

        fun fire(event: PollEvent) {
            val woken = synchronized(guard) {
                if (forgotten) return
                val ready = listOfNotNull(
                    reader?.takeIf { event.readable },
                    writer?.takeIf { event.writable },
                )
                ready.forEach(::forgetWaiter)
                // One-shot: a waiter this did not wake needs the descriptor armed again.
                val refusal = arm()
                val stranded = if (refusal is Result.Error) listOfNotNull(reader, writer) else emptyList()
                stranded.forEach(::forgetWaiter)
                ready.map { Wake(it, Ok(Unit)) } + stranded.map { Wake(it, refusal) }
            }
            woken.forEach { (val waiter, val answer) -> waiter.resume(answer) }
        }

        fun fail(error: SocketError.Failed) {
            val woken = synchronized(guard) {
                failure = error
                listOfNotNull(reader, writer).also { it.forEach(::forgetWaiter) }
            }
            woken.forEach { it.resume(Err(error)) }
        }

        private fun forgetWaiter(waiter: CancellableContinuation<EmptyResult<SocketError>>) {
            if (reader === waiter) reader = null
            if (writer === waiter) writer = null
        }

        /** Arms the descriptor for what its waiters wait on; called holding [guard]. */
        private fun arm(): EmptyResult<SocketError.Failed> {
            // From the waiter's own thread: a blocked epoll_wait sees the change at once, so nothing wakes it for this.
            if ((reader == null && writer == null) || forgotten) return Ok(Unit)
            val event = PollEvent(id, readable = reader != null, writable = writer != null)
            val armed = calls.arm(instance.fds.epoll, fd, event, add = !added)
            if (armed is Result.Success) added = true
            return armed
        }
    }
}

private data class Ready(val readiness: SharedPoller.Readiness, val event: PollEvent)

private data class Wake(
    val waiter: CancellableContinuation<EmptyResult<SocketError>>,
    val answer: EmptyResult<SocketError>,
)
