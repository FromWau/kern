package com.fromwau.kern.fs.coroutines

import com.fromwau.kern.ffm.CapturedErrno
import com.fromwau.kern.ffm.DescriptorFlag
import com.fromwau.kern.ffm.POLLIN
import com.fromwau.kern.ffm.PollFd
import com.fromwau.kern.ffm.cString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.encodedBytes
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.JAVA_BYTE
import java.lang.foreign.ValueLayout.JAVA_INT
import java.lang.foreign.ValueLayout.JAVA_LONG
import java.lang.foreign.ValueLayout.JAVA_SHORT

/**
 * The inotify calls reached through FFM on Linux. Its calls are looked up when it is made, so a JDK that denies native
 * access refuses it there, once.
 */
internal class FfmInotifyCalls : InotifyCalls {
    private val inotifyInit1 = Downcall.INOTIFY_INIT1.bind()
    private val eventfdCall = Downcall.EVENTFD.bind()
    private val inotifyAddWatch = Downcall.INOTIFY_ADD_WATCH.bind()
    private val inotifyRmWatch = Downcall.INOTIFY_RM_WATCH.bind()
    private val readCall = Downcall.READ.bind()
    private val pollCall = Downcall.POLL.bind()
    private val writeCall = Downcall.WRITE.bind()
    private val closeCall = Downcall.CLOSE.bind()

    private fun MemorySegment.errnoNumber(): Int = CapturedErrno.of(this)

    override fun inotifyInit(): Int = Arena.ofConfined().use { arena ->
        val state = CapturedErrno.allocate(arena)
        (inotifyInit1.invokeWithArguments(state, OPEN_FLAGS) as Int).orMinusErrno(state)
    }

    override fun eventfd(): Int = Arena.ofConfined().use { arena ->
        val state = CapturedErrno.allocate(arena)
        (eventfdCall.invokeWithArguments(state, 0, OPEN_FLAGS) as Int).orMinusErrno(state)
    }

    private fun Int.orMinusErrno(state: MemorySegment): Int = if (this < 0) -state.errnoNumber() else this

    override fun addWatch(
        fd: Int,
        path: Path,
        mask: Int,
    ): AddedWatch = Arena.ofConfined().use { arena ->
        val state = CapturedErrno.allocate(arena)
        val wd = inotifyAddWatch.invokeWithArguments(state, fd, cString(arena, path.encodedBytes()), mask) as Int
        addedWatch(wd, state.errnoNumber())
    }

    override fun removeWatch(
        fd: Int,
        wd: Int,
    ) {
        val _ = inotifyRmWatch.invokeWithArguments(fd, wd)
    }

    override fun await(
        fds: InotifyFds,
        millis: Int,
    ): InotifyWait = Arena.ofConfined().use { arena ->
        val state = CapturedErrno.allocate(arena)
        // Zeroed, so no revents yet.
        val requests = arena.allocate(PollFd.LAYOUT, 2)
        val wakeAt = PollFd.BYTES
        requests.set(JAVA_INT, PollFd.FD, fds.inotify)
        requests.set(JAVA_SHORT, PollFd.EVENTS, POLLIN)
        requests.set(JAVA_INT, wakeAt + PollFd.FD, fds.wake)
        requests.set(JAVA_SHORT, wakeAt + PollFd.EVENTS, POLLIN)
        val ready = pollCall.invokeWithArguments(state, requests, 2L, millis) as Int
        inotifyWait(ready, requests.get(JAVA_SHORT, wakeAt + PollFd.REVENTS).toInt(), state.errnoNumber())
    }

    override fun read(fd: Int): List<InotifyRecord>? = Arena.ofConfined().use { arena ->
        val state = CapturedErrno.allocate(arena)
        val buffer = arena.allocate(INOTIFY_BUFFER_BYTES.toLong(), 8)
        val length = readCall.invokeWithArguments(state, fd, buffer, INOTIFY_BUFFER_BYTES.toLong()) as Long
        if (length < 0) return failedRead(state.errnoNumber())
        inotifyRecords(buffer.asSlice(0, length).toArray(JAVA_BYTE), length.toInt())
    }

    override fun wake(fds: InotifyFds) {
        Arena.ofConfined().use { arena ->
            val one = arena.allocate(JAVA_LONG)
            one.set(JAVA_LONG, 0, 1L)
            val _ = writeCall.invokeWithArguments(fds.wake, one, 8L)
        }
    }

    override fun close(fd: Int) {
        val _ = closeCall.invokeWithArguments(fd)
    }

    private companion object {
        val OPEN_FLAGS = DescriptorFlag.NONBLOCK.bit or DescriptorFlag.CLOEXEC.bit
    }
}
