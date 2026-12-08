package com.fromwau.kern.socket

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.JAVA_INT
import java.lang.foreign.ValueLayout.JAVA_LONG

internal actual val systemPollerCalls: PollerCalls = FfmPollerCalls

/** epoll and eventfd through the JDK's foreign function API. */
private object FfmPollerCalls : PollerCalls {
    override fun open(): Result<PollerFds, SocketError.Failed> = Arena.ofConfined().use { arena ->
        val call = LibC.Call(arena)
        val epoll = LibC.epollCreate(call)
        if (epoll < 0) return Err(SocketCall.EpollCreate.failed(call.errno))
        val wake = LibC.eventfd(call)
        if (wake < 0) {
            val error = SocketCall.EventFd.failed(call.errno)
            LibC.close(epoll)
            return Err(error)
        }
        val event = arena.allocate(LibC.Layout.EPOLL_EVENT_BYTES)
        event.set(JAVA_INT, 0, EpollFlag.IN.bit)
        event.set(UNALIGNED_LONG, LibC.Layout.EPOLL_DATA, WAKE_ID)
        if (LibC.epollCtl(call, epoll, EpollControl.ADD, wake, event) < 0) {
            val error = SocketCall.EpollCtl.failed(call.errno)
            LibC.close(wake)
            LibC.close(epoll)
            return Err(error)
        }
        Ok(PollerFds(epoll, wake))
    }

    override fun arm(
        epoll: Int,
        fd: Int,
        event: PollEvent,
        add: Boolean,
    ): EmptyResult<SocketError.Failed> = Arena.ofConfined().use { arena ->
        val call = LibC.Call(arena)
        val wanted = arena.allocate(LibC.Layout.EPOLL_EVENT_BYTES)
        val readable = if (event.readable) EpollFlag.IN.bit or EpollFlag.RDHUP.bit else 0
        val writable = if (event.writable) EpollFlag.OUT.bit else 0
        wanted.set(JAVA_INT, 0, readable or writable or EpollFlag.ONESHOT.bit)
        wanted.set(UNALIGNED_LONG, LibC.Layout.EPOLL_DATA, event.id)
        val operation = if (add) EpollControl.ADD else EpollControl.MOD
        if (LibC.epollCtl(call, epoll, operation, fd, wanted) < 0) {
            Err(SocketCall.EpollCtl.failed(call.errno))
        } else {
            Ok(Unit)
        }
    }

    override fun disarm(
        epoll: Int,
        fd: Int,
    ) {
        Arena.ofConfined().use { arena ->
            val _ = LibC.epollCtl(LibC.Call(arena), epoll, EpollControl.DEL, fd, MemorySegment.NULL)
        }
    }

    override fun await(epoll: Int): Result<List<PollEvent>, SocketError.Failed> = Arena.ofConfined().use { arena ->
        val call = LibC.Call(arena)
        val events = arena.allocate(LibC.Layout.EPOLL_EVENT_BYTES * BATCH)
        val count = LibC.epollWait(call, epoll, events, BATCH)
        if (count < 0) return failedPollWait(call.errno)
        Ok(
            List(count) { index ->
                val event = events.asSlice(index * LibC.Layout.EPOLL_EVENT_BYTES)
                pollEvent(event.get(UNALIGNED_LONG, LibC.Layout.EPOLL_DATA), event.get(JAVA_INT, 0))
            },
        )
    }

    override fun wake(fds: PollerFds) {
        Arena.ofConfined().use { arena ->
            val one = arena.allocate(JAVA_LONG)
            one.set(JAVA_LONG, 0, 1)
            // Fails only once the counter is near overflow, which leaves the descriptor readable all the same.
            val _ = LibC.signal(LibC.Call(arena), fds.wake, one)
        }
    }

    override fun close(fds: PollerFds) {
        LibC.close(fds.wake)
        LibC.close(fds.epoll)
    }

    override fun startThread(
        name: String,
        body: () -> Unit,
    ): Result<PollerThread, SocketError.Failed> = startPollerThread(name, body)

    private const val BATCH = 64

    // x86-64 packs epoll_event, which puts its 64-bit data at offset 4.
    private val UNALIGNED_LONG = JAVA_LONG.withByteAlignment(1)
}

/** What [events] of the descriptor numbered [id] say: an error or a hang-up wakes its reader and its writer. */
private fun pollEvent(
    id: Long,
    events: Int,
): PollEvent {
    val failed = EpollFlag.ERR.isIn(events) || EpollFlag.HUP.isIn(events)
    return PollEvent(
        id = id,
        readable = failed || EpollFlag.IN.isIn(events) || EpollFlag.RDHUP.isIn(events),
        writable = failed || EpollFlag.OUT.isIn(events),
    )
}

internal actual fun startPollerThread(
    name: String,
    body: () -> Unit,
): Result<PollerThread, SocketError.Failed> {
    val thread = try {
        Thread.ofPlatform().name(name).daemon().start(body)
    } catch (refused: OutOfMemoryError) {
        // The JDK's answer when the system starts no more threads, which keeps the errno to itself.
        return Err(SocketError.Failed(SocketCall.ThreadCreate, SystemCause.NoResources, errno = null))
    }
    return Ok(JvmPollerThread(thread))
}

private class JvmPollerThread(private val thread: Thread) : PollerThread {
    override val isCurrent: Boolean get() = Thread.currentThread() === thread

    override fun join() {
        var interrupted = false
        while (true) {
            try {
                thread.join()
                break
            } catch (_: InterruptedException) {
                interrupted = true
            }
        }
        // The close that waited here keeps its promise, and the caller still learns of the interrupt.
        if (interrupted) Thread.currentThread().interrupt()
    }

    // A JVM thread is freed once it ends, joined or not.
    override fun detach() {}
}
