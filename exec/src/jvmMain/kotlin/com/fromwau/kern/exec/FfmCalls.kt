package com.fromwau.kern.exec

import com.fromwau.kern.ffm.CapturedErrno
import com.fromwau.kern.ffm.POLLIN
import com.fromwau.kern.ffm.PollFd
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.JAVA_BYTE
import java.lang.foreign.ValueLayout.JAVA_INT
import java.lang.foreign.ValueLayout.JAVA_LONG
import java.lang.foreign.ValueLayout.JAVA_SHORT

// <sys/ioctl.h> on x86_64 Linux.
private const val FIONREAD = 0x541BL

// glibc's siginfo_t is 128 bytes.
private const val SIGINFO_BYTES = 128L
private const val SIGINFO_CODE = 8L
private const val SIGINFO_STATUS = 24L

// A reader polls at most its two pipes, the pidfd and the wake.
private const val MOST_POLLED = 4L

/**
 * [ChildCalls] through libc by FFM, passing memory from [arena], each piece allocated at its first use. Every call but
 * close uses that memory, so one thread at a time: the reader thread, or callers under one lock.
 */
internal class FfmCalls(private val arena: Arena) : ChildCalls {
    private val state by unshared { CapturedErrno.allocate(arena) }
    private val watched by unshared { arena.allocate(PollFd.LAYOUT, MOST_POLLED) }
    private val nativeBuffer by unshared { arena.allocate(READ_SIZE.toLong()) }
    private val siginfo by unshared { arena.allocate(SIGINFO_BYTES, 8) }
    private val count by unshared { arena.allocate(JAVA_INT) }
    private val eventfdValue by unshared { arena.allocate(JAVA_LONG) }

    override fun poll(fds: IntArray, ready: BooleanArray): Int {
        fds.forEachIndexed { index, fd ->
            val offset = index * PollFd.BYTES
            watched.set(JAVA_INT, offset + PollFd.FD, fd)
            watched.set(JAVA_SHORT, offset + PollFd.EVENTS, POLLIN)
            watched.set(JAVA_SHORT, offset + PollFd.REVENTS, 0.toShort())
        }
        if ((Libc.poll.invokeWithArguments(state, watched, fds.size.toLong(), -1) as Int) < 0) return CapturedErrno.of(state)
        fds.indices.forEach { ready[it] = watched.get(JAVA_SHORT, it * PollFd.BYTES + PollFd.REVENTS).toInt() != 0 }
        return 0
    }

    override fun read(fd: Int, buffer: ByteArray, size: Int): CallAnswer {
        val read = (Libc.read.invokeWithArguments(state, fd, nativeBuffer, size.toLong()) as Long).toInt()
        if (read < 0) return CallAnswer.failed(CapturedErrno.of(state))
        MemorySegment.copy(nativeBuffer, JAVA_BYTE, 0L, buffer, 0, read)
        return CallAnswer.of(read)
    }

    override fun pending(fd: Int): Int =
        if (Libc.ioctl.invokeWithArguments(state, fd, FIONREAD, count) as Int == 0) count.get(JAVA_INT, 0) else -1

    override fun waitid(idType: Int, id: Int, options: Int): Waited {
        if (Libc.waitid.invokeWithArguments(state, idType, id, siginfo, options) as Int != 0) {
            return Waited.Failed(CapturedErrno.of(state))
        }
        return Waited.Ended(siginfo.get(JAVA_INT, SIGINFO_CODE), siginfo.get(JAVA_INT, SIGINFO_STATUS))
    }

    override fun kill(pid: Int, signal: Int): Int =
        if (Libc.kill.invokeWithArguments(state, pid, signal) as Int == 0) 0 else CapturedErrno.of(state)

    override fun close(fd: Int) = closeFd(fd)

    override fun wake(fd: Int) {
        eventfdValue.set(JAVA_LONG, 0, 1L)
        val _ = Libc.write.invokeWithArguments(state, fd, eventfdValue, 8L)
    }

    override fun takeWake(fd: Int) {
        val _ = Libc.read.invokeWithArguments(state, fd, eventfdValue, 8L)
    }
}

private fun <T> unshared(initializer: () -> T): Lazy<T> = lazy(LazyThreadSafetyMode.NONE, initializer)
