package com.fromwau.kern.fs.coroutines

import com.fromwau.kern.ffm.CapturedErrno
import com.fromwau.kern.ffm.DescriptorFlag
import com.fromwau.kern.ffm.POLLIN
import com.fromwau.kern.ffm.PollFd
import com.fromwau.kern.ffm.cString
import com.fromwau.kern.ffm.libcHandle
import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_BYTE
import java.lang.foreign.ValueLayout.JAVA_INT
import java.lang.foreign.ValueLayout.JAVA_LONG
import java.lang.foreign.ValueLayout.JAVA_SHORT

/**
 * The inotify calls reached through FFM on Linux. Its calls are looked up when it is made, so a JDK that denies native
 * access refuses it there, once.
 */
internal class FfmInotifyCalls : InotifyCalls {
    private val errnoState = CapturedErrno.OPTION

    private val inotifyInit1 = libcHandle("inotify_init1", FunctionDescriptor.of(JAVA_INT, JAVA_INT), errnoState)
    private val eventfdCall = libcHandle("eventfd", FunctionDescriptor.of(JAVA_INT, JAVA_INT, JAVA_INT), errnoState)
    private val inotifyAddWatch = libcHandle(
        "inotify_add_watch",
        FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS, JAVA_INT),
        errnoState,
    )
    private val inotifyRmWatch = libcHandle("inotify_rm_watch", FunctionDescriptor.of(JAVA_INT, JAVA_INT, JAVA_INT))
    private val readCall = libcHandle(
        "read",
        FunctionDescriptor.of(JAVA_LONG, JAVA_INT, ADDRESS, JAVA_LONG),
        errnoState,
    )
    private val pollCall = libcHandle("poll", FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_LONG, JAVA_INT), errnoState)
    private val writeCall = libcHandle("write", FunctionDescriptor.of(JAVA_LONG, JAVA_INT, ADDRESS, JAVA_LONG))
    private val closeCall = libcHandle("close", FunctionDescriptor.of(JAVA_INT, JAVA_INT))

    private fun MemorySegment.errnoNumber(): Int = CapturedErrno.of(this)

    private fun MemorySegment.failed(call: String): String = callFailed(call, errnoNumber())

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
        path: String,
        mask: Int,
    ): AddedWatch = Arena.ofConfined().use { arena ->
        val state = CapturedErrno.allocate(arena)
        val wd = inotifyAddWatch.invokeWithArguments(state, fd, cString(arena, path), mask) as Int
        addedWatch(wd, state.errnoNumber()) { state.failed("inotify_add_watch $path") }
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
