package com.fromwau.kern.fs.coroutines

import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ULongVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.convert
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.plus
import kotlinx.cinterop.pointed
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.toKString
import kotlinx.cinterop.value
import kotlinx.io.files.Path
import platform.linux.EFD_CLOEXEC
import platform.linux.EFD_NONBLOCK
import platform.linux.IN_CLOEXEC
import platform.linux.IN_NONBLOCK
import platform.linux.eventfd
import platform.linux.inotify_add_watch
import platform.linux.inotify_event
import platform.linux.inotify_init1
import platform.linux.inotify_rm_watch
import platform.posix.EAGAIN
import platform.posix.EINTR
import platform.posix.ENOENT
import platform.posix.ENOSPC
import platform.posix.ENOTDIR
import platform.posix.POLLIN
import platform.posix.errno
import platform.posix.poll
import platform.posix.pollfd
import platform.posix.read
import platform.posix.strerror
import platform.posix.write

// Room for many events at once; one event is at most its header and a name of NAME_MAX + 1 bytes.
private const val BUFFER_BYTES = 64 * 1024

private val inotify = SharedInotify(NativeInotifyCalls)

/** A watch on each of [folders] and on each file of its names in it, in the process's one inotify instance. */
internal actual fun openFolderWaker(
    folders: Map<Path, Set<String>>,
    above: Map<Path, Set<String>>?,
): FolderWatch = inotify.subscribe(folders, above)

@OptIn(ExperimentalForeignApi::class)
private object NativeInotifyCalls : InotifyCalls {
    override fun open(): OpenedInotify {
        val inotify = inotify_init1(IN_NONBLOCK or IN_CLOEXEC)
        if (inotify < 0) return OpenedInotify.Refused(failed("inotify_init1"))
        val wake = eventfd(0.convert(), EFD_NONBLOCK or EFD_CLOEXEC)
        if (wake < 0) {
            val why = failed("eventfd")
            val _ = platform.posix.close(inotify)
            return OpenedInotify.Refused(why)
        }
        return InotifyFds(inotify, wake)
    }

    override fun addWatch(
        fd: Int,
        path: String,
        mask: Int,
    ): AddedWatch {
        val wd = inotify_add_watch(fd, path, mask.convert())
        return when {
            wd >= 0 -> AddedWatch.Added(wd)
            errno == ENOENT || errno == ENOTDIR -> AddedWatch.Missing
            errno == ENOSPC -> AddedWatch.LimitReached(failed("inotify_add_watch $path"))
            else -> AddedWatch.Refused(failed("inotify_add_watch $path"))
        }
    }

    /** Why [call] failed, by the errno it left and the system's text for it. */
    private fun failed(call: String): String = callFailed(call, errno, strerror(errno)?.toKString())

    override fun removeWatch(
        fd: Int,
        wd: Int,
    ) {
        val _ = inotify_rm_watch(fd, wd)
    }

    override fun await(
        fds: InotifyFds,
        millis: Int,
    ): InotifyWait = memScoped {
        val requests = allocArray<pollfd>(2)
        requests[0].fd = fds.inotify
        requests[0].events = POLLIN.convert()
        requests[1].fd = fds.wake
        requests[1].events = POLLIN.convert()
        val ready = poll(requests, 2u, millis)
        when {
            ready > 0 && requests[1].revents.toInt() == 0 -> InotifyWait.Ready
            ready >= 0 || errno == EINTR -> InotifyWait.Quiet
            else -> InotifyWait.Failed
        }
    }

    override fun read(fd: Int): List<InotifyRecord>? = memScoped {
        val buffer = allocArray<ByteVar>(BUFFER_BYTES)
        val length = read(fd, buffer, BUFFER_BYTES.convert())
        if (length < 0) return if (errno == EAGAIN || errno == EINTR) emptyList() else null
        val records = mutableListOf<InotifyRecord>()
        val header = sizeOf<inotify_event>()
        var offset = 0L
        while (offset < length) {
            val event = (buffer + offset)!!.reinterpret<inotify_event>().pointed
            val name = if (event.len == 0u) null else (buffer + offset + header)!!.toKString()
            records += InotifyRecord(event.wd, event.mask.toInt(), name)
            offset += header + event.len.toLong()
        }
        records
    }

    override fun wake(fds: InotifyFds) {
        memScoped {
            val one = alloc<ULongVar>()
            one.value = 1u
            val _ = write(fds.wake, one.ptr, 8u)
        }
    }

    override fun close(fds: InotifyFds) {
        val _ = platform.posix.close(fds.inotify)
        val _ = platform.posix.close(fds.wake)
    }
}
