package com.fromwau.kern.socket

import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.onError
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** What was written to a [connection] and not taken yet, sent on in the background even after a close. */
internal class Outbox(
    private val connection: Connection,
    private val users: Users,
) {
    // Guards everything below; held only around calls that never wait.
    private val lock = SynchronizedObject()
    private val queue = ArrayDeque<Pending>()
    private var unsent = 0L
    private var failure: SocketError? = null
    private var draining = false

    /** Moves on each time something was sent or the sending failed, which a write waiting for room watches. */
    private val progress = MutableStateFlow(0L)

    /** Queues [bytes] with [fds] for a holder of a use, and returns once [fds] and all but [BACKLOG_BYTES] went out. */
    suspend fun send(
        bytes: ByteArray,
        fds: List<OwnedFd>,
    ): EmptyResult<SocketError> {
        val pending = Pending(bytes, fds)
        synchronized(lock) {
            failure?.let { return Err(it) }
            if (bytes.isEmpty()) return Ok(Unit)
            queue.addLast(pending)
            unsent += bytes.size
            if (!draining) sendWhatFits()
            if (queue.isNotEmpty() && !draining && failure == null) {
                // Shares the caller's use, so a close made from here on still lets the drain finish what it started.
                users.share()
                draining = true
                drainers.launch { drain() }
            }
        }
        val waited = awaitRoom { pending.fdsSent && unsent <= BACKLOG_BYTES }
        if (waited is Result.Success) return waited
        // A write a close ended before its first byte went out is dropped, so its caller may close the fds at once.
        return synchronized(lock) {
            when {
                failure != null -> waited
                pending.offset == 0 && queue.remove(pending) -> {
                    unsent -= bytes.size
                    waited
                }

                else -> Ok(Unit)
            }
        }
    }

    /** Returns once everything queued is sent. */
    suspend fun flush(): EmptyResult<SocketError> = awaitRoom { unsent == 0L }

    private suspend fun awaitRoom(enough: () -> Boolean): EmptyResult<SocketError> {
        while (true) {
            val seen = synchronized(lock) {
                failure?.let { return Err(it) }
                if (enough()) return Ok(Unit)
                progress.value
            }
            users.awaitUnlessClosed {
                progress.first { it != seen }
                Ok(Unit)
            }.onError { return Err(it) }
        }
    }

    private suspend fun drain() {
        try {
            while (true) {
                val done = synchronized(lock) {
                    sendWhatFits()
                    (queue.isEmpty() || failure != null).also { if (it) draining = false }
                }
                if (done) return
                val waited = connection.awaitWritable()
                if (waited is Result.Error) {
                    synchronized(lock) {
                        fail(waited.error)
                        draining = false
                    }
                    return
                }
            }
        } finally {
            users.leave()
        }
    }

    /** Sends from the head of the queue until the system takes no more; called holding [lock]. */
    private fun sendWhatFits() {
        while (true) {
            val head = queue.firstOrNull() ?: return
            val fds = if (head.offset == 0) head.fds else emptyList()
            when (val sent = connection.send(head.bytes, head.offset, fds)) {
                is Sent.Bytes -> {
                    head.offset += sent.count
                    unsent -= sent.count
                    if (head.offset == head.bytes.size) queue.removeFirst()
                    progress.value++
                }

                Sent.NothingYet -> return
                is Sent.Failed -> return fail(sent.error)
            }
        }
    }

    /** Drops what is queued, whose writers learn [error], as does every write after; called holding [lock]. */
    private fun fail(error: SocketError) {
        failure = error
        queue.clear()
        unsent = 0
        progress.value++
    }

    private class Pending(val bytes: ByteArray, val fds: List<OwnedFd>) {
        var offset = 0

        // Descriptors go out with the first byte, so once any was sent the caller may close its own.
        val fdsSent: Boolean get() = fds.isEmpty() || offset > 0
    }

    private companion object {
        /** How much a write may leave unsent, so a peer that reads only after it has written does not deadlock us. */
        const val BACKLOG_BYTES = 1024L * 1024

        /** Where every socket's drain runs, each only while its socket has bytes the system has not taken. */
        val drainers = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}

