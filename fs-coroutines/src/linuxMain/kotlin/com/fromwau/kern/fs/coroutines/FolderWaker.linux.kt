package com.fromwau.kern.fs.coroutines

import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.cPath
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ULongVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.convert
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import platform.linux.EFD_CLOEXEC
import platform.linux.EFD_NONBLOCK
import platform.linux.IN_CLOEXEC
import platform.linux.IN_NONBLOCK
import platform.linux.inotify_add_watch
import platform.linux.inotify_init1
import platform.linux.inotify_rm_watch
import platform.posix.POLLIN
import platform.posix.errno
import platform.posix.poll
import platform.posix.pollfd
import platform.posix.read
import platform.posix.write

private val inotify = SharedInotify(NativeInotifyCalls)

/** A watch on each of [folders] and on each file of its names in it, in the process's one inotify instance. */
internal actual fun openFolderWaker(
    folders: Map<Path, Set<OsString>>,
    above: Map<Path, Set<OsString>>?,
): FolderWatch = inotify.subscribe(folders, above)

@OptIn(ExperimentalForeignApi::class)
private object NativeInotifyCalls : InotifyCalls {
    override fun inotifyInit(): Int = inotify_init1(IN_NONBLOCK or IN_CLOEXEC).orMinusErrno()

    override fun eventfd(): Int = platform.linux.eventfd(0.convert(), EFD_NONBLOCK or EFD_CLOEXEC).orMinusErrno()

    private fun Int.orMinusErrno(): Int = if (this < 0) -errno else this

    override fun addWatch(
        fd: Int,
        path: Path,
        mask: Int,
    ): AddedWatch = memScoped {
        val wd = inotify_add_watch(fd, cPath(path), mask.convert())
        addedWatch(wd, errno)
    }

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
        inotifyWait(ready, requests[1].revents.toInt(), errno)
    }

    override fun read(fd: Int): List<InotifyRecord>? {
        val buffer = ByteArray(INOTIFY_BUFFER_BYTES)
        val length = buffer.usePinned { read(fd, it.addressOf(0), INOTIFY_BUFFER_BYTES.convert()) }
        if (length < 0) return failedRead(errno)
        return inotifyRecords(buffer, length.toInt())
    }

    override fun wake(fds: InotifyFds) {
        memScoped {
            val one = alloc<ULongVar>()
            one.value = 1u
            val _ = write(fds.wake, one.ptr, 8u)
        }
    }

    override fun close(fd: Int) {
        val _ = platform.posix.close(fd)
    }
}
