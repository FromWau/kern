package com.fromwau.kern.fs.coroutines

import com.fromwau.kern.text.encodeUtf8
import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemoryLayout
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_INT
import java.lang.foreign.ValueLayout.JAVA_LONG
import java.lang.foreign.ValueLayout.JAVA_SHORT
import java.lang.invoke.MethodHandle
import java.lang.invoke.VarHandle

/** The errno values the calls below decide on, by their Linux numbers, the same on x86_64 and aarch64. */
private enum class Errno(val number: Int) {
    ENOENT(2),
    EINTR(4),
    EAGAIN(11),
    ENOTDIR(20),
    ENOSPC(28),
    ;

    companion object {
        fun fromOrNull(number: Int): Errno? = entries.firstOrNull { it.number == number }
    }
}

/** The `inotify_init1` and `eventfd` flags, which share their values, the same on x86_64 and aarch64. */
private enum class InitFlag(val bit: Int) {
    NONBLOCK(0x800),
    CLOEXEC(0x80000),
}

private const val POLLIN: Short = 1
private const val BUFFER_BYTES = 64L * 1024
private const val EVENT_HEADER = 16L

/**
 * The inotify calls reached through FFM, found by name from the JVM's `openFolderWaker`, on Linux from Java 22 on. Its
 * calls are looked up when it is made, so a JDK that denies native access refuses it there, once.
 */
internal class FfmInotifyCalls : InotifyCalls {
    private val linker = Linker.nativeLinker()
    private val errnoState = Linker.Option.captureCallState("errno")
    private val stateLayout = Linker.Option.captureStateLayout()
    private val errnoHandle: VarHandle = stateLayout.varHandle(MemoryLayout.PathElement.groupElement("errno"))

    private fun handle(name: String, descriptor: FunctionDescriptor, vararg options: Linker.Option): MethodHandle =
        linker.downcallHandle(linker.defaultLookup().find(name).orElseThrow(), descriptor, *options)

    private val inotifyInit1 = handle("inotify_init1", FunctionDescriptor.of(JAVA_INT, JAVA_INT), errnoState)
    private val eventfd = handle("eventfd", FunctionDescriptor.of(JAVA_INT, JAVA_INT, JAVA_INT), errnoState)
    private val inotifyAddWatch = handle(
        "inotify_add_watch",
        FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS, JAVA_INT),
        errnoState,
    )
    private val inotifyRmWatch = handle("inotify_rm_watch", FunctionDescriptor.of(JAVA_INT, JAVA_INT, JAVA_INT))
    private val readCall = handle("read", FunctionDescriptor.of(JAVA_LONG, JAVA_INT, ADDRESS, JAVA_LONG), errnoState)
    private val pollCall = handle("poll", FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_LONG, JAVA_INT), errnoState)
    private val writeCall = handle("write", FunctionDescriptor.of(JAVA_LONG, JAVA_INT, ADDRESS, JAVA_LONG))
    private val closeCall = handle("close", FunctionDescriptor.of(JAVA_INT, JAVA_INT))

    private fun MemorySegment.errnoNumber(): Int = errnoHandle.get(this, 0L) as Int

    private fun MemorySegment.errno(): Errno? = Errno.fromOrNull(errnoNumber())

    private fun MemorySegment.failed(call: String): String = callFailed(call, errnoNumber(), errno()?.name)

    override fun open(): OpenedInotify = Arena.ofConfined().use { arena ->
        val state = arena.allocate(stateLayout)
        val flags = InitFlag.NONBLOCK.bit or InitFlag.CLOEXEC.bit
        val inotify = inotifyInit1.invokeWithArguments(state, flags) as Int
        if (inotify < 0) return OpenedInotify.Refused(state.failed("inotify_init1"))
        val wake = eventfd.invokeWithArguments(state, 0, flags) as Int
        if (wake < 0) {
            val why = state.failed("eventfd")
            val _ = closeCall.invokeWithArguments(inotify)
            return OpenedInotify.Refused(why)
        }
        InotifyFds(inotify, wake)
    }

    override fun addWatch(
        fd: Int,
        path: String,
        mask: Int,
    ): AddedWatch = Arena.ofConfined().use { arena ->
        val state = arena.allocate(stateLayout)
        val wd = inotifyAddWatch.invokeWithArguments(state, fd, cString(arena, path), mask) as Int
        when {
            wd >= 0 -> AddedWatch.Added(wd)
            else -> when (state.errno()) {
                Errno.ENOENT, Errno.ENOTDIR -> AddedWatch.Missing
                Errno.ENOSPC -> AddedWatch.LimitReached(state.failed("inotify_add_watch $path"))
                else -> AddedWatch.Refused(state.failed("inotify_add_watch $path"))
            }
        }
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
        val state = arena.allocate(stateLayout)
        // Two struct pollfd of an int fd, a short events and a short revents each; zeroed, so no revents yet.
        val requests = arena.allocate(16, 4)
        requests.set(JAVA_INT, 0, fds.inotify)
        requests.set(JAVA_SHORT, 4, POLLIN)
        requests.set(JAVA_INT, 8, fds.wake)
        requests.set(JAVA_SHORT, 12, POLLIN)
        val ready = pollCall.invokeWithArguments(state, requests, 2L, millis) as Int
        when {
            ready > 0 && requests.get(JAVA_SHORT, 14) == 0.toShort() -> InotifyWait.Ready
            ready >= 0 || state.errno() == Errno.EINTR -> InotifyWait.Quiet
            else -> InotifyWait.Failed
        }
    }

    override fun read(fd: Int): List<InotifyRecord>? = Arena.ofConfined().use { arena ->
        val state = arena.allocate(stateLayout)
        val buffer = arena.allocate(BUFFER_BYTES, 8)
        val length = readCall.invokeWithArguments(state, fd, buffer, BUFFER_BYTES) as Long
        if (length < 0) {
            val errno = state.errno()
            return if (errno == Errno.EAGAIN || errno == Errno.EINTR) emptyList() else null
        }
        val records = mutableListOf<InotifyRecord>()
        var offset = 0L
        while (offset < length) {
            val nameBytes = buffer.get(JAVA_INT, offset + 12)
            val name = if (nameBytes == 0) null else buffer.getString(offset + EVENT_HEADER)
            records += InotifyRecord(buffer.get(JAVA_INT, offset), buffer.get(JAVA_INT, offset + 4), name)
            offset += EVENT_HEADER + nameBytes
        }
        records
    }

    override fun wake(fds: InotifyFds) {
        Arena.ofConfined().use { arena ->
            val one = arena.allocate(JAVA_LONG)
            one.set(JAVA_LONG, 0, 1L)
            val _ = writeCall.invokeWithArguments(fds.wake, one, 8L)
        }
    }

    override fun close(fds: InotifyFds) {
        val _ = closeCall.invokeWithArguments(fds.inotify)
        val _ = closeCall.invokeWithArguments(fds.wake)
    }
}

/** [text] as a NUL-terminated UTF-8 C string in [arena], each unpaired surrogate as U+FFFD, as native passes it. */
private fun cString(arena: Arena, text: String): MemorySegment {
    val bytes = text.encodeUtf8()
    // Zeroed, so the byte after the copy ends the string.
    return arena.allocate(bytes.size + 1L).copyFrom(MemorySegment.ofArray(bytes))
}
