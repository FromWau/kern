@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.exec

import com.fromwau.kern.exec.spawn.kern_exec_pending
import com.fromwau.kern.exec.spawn.kern_exec_take_wake
import com.fromwau.kern.exec.spawn.kern_exec_wake
import com.fromwau.kern.exec.spawn.kern_exec_waitid
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.convert
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import platform.posix.POLLIN
import platform.posix.errno
import platform.posix.pollfd

/** [ChildCalls] through Kotlin/Native's libc bindings and spawn.def. */
internal object LinuxCalls : ChildCalls {
    override fun poll(fds: IntArray, ready: BooleanArray): Int = memScoped {
        val watched = allocArray<pollfd>(fds.size)
        fds.forEachIndexed { index, fd ->
            watched[index].fd = fd
            watched[index].events = POLLIN.toShort()
            watched[index].revents = 0
        }
        if (platform.posix.poll(watched, fds.size.convert(), -1) < 0) return errno
        fds.indices.forEach { ready[it] = watched[it].revents.toInt() != 0 }
        0
    }

    override fun read(fd: Int, buffer: ByteArray, size: Int): CallAnswer {
        val count = buffer.usePinned { platform.posix.read(fd, it.addressOf(0), size.convert()) }.toInt()
        return if (count < 0) CallAnswer.failed(errno) else CallAnswer.of(count)
    }

    override fun pending(fd: Int): Int = kern_exec_pending(fd)

    override fun waitid(idType: Int, id: Int, options: Int): Waited = memScoped {
        val code = alloc<IntVar>()
        val status = alloc<IntVar>()
        val failure = kern_exec_waitid(idType, id, options, code.ptr, status.ptr)
        if (failure != 0) Waited.Failed(failure) else Waited.Ended(code.value, status.value)
    }

    override fun kill(pid: Int, signal: Int): Int = if (platform.posix.kill(pid, signal) == 0) 0 else errno

    override fun close(fd: Int) {
        if (fd >= 0) platform.posix.close(fd)
    }

    override fun wake(fd: Int) = kern_exec_wake(fd)

    override fun takeWake(fd: Int) = kern_exec_take_wake(fd)
}
