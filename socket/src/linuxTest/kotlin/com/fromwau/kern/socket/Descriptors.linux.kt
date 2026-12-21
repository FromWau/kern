package com.fromwau.kern.socket

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.convert
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.usePinned
import platform.posix.FD_CLOEXEC
import platform.posix.F_GETFD
import platform.posix.fcntl
import platform.posix.pipe
import platform.posix.read
import platform.posix.write
import kotlin.concurrent.atomics.ExperimentalAtomicApi

@OptIn(ExperimentalForeignApi::class)
internal actual fun pipe(): Pipe = memScoped {
    val ends = allocArray<IntVar>(2)
    check(pipe(ends) == 0) { "pipe failed" }
    Pipe(readEnd = OwnedFd(ends[0]), writeEnd = OwnedFd(ends[1]))
}

@OptIn(ExperimentalForeignApi::class)
internal actual fun OwnedFd.writeAll(bytes: ByteArray) {
    bytes.usePinned { check(write(number, it.addressOf(0), bytes.size.convert()) == bytes.size.toLong()) }
}

@OptIn(ExperimentalForeignApi::class)
internal actual fun OwnedFd.readExactly(count: Int): ByteArray {
    val bytes = ByteArray(count)
    var got = 0
    bytes.usePinned { pinned ->
        while (got < count) {
            val read = read(number, pinned.addressOf(got), (count - got).convert())
            check(read > 0) { "read failed after $got bytes" }
            got += read.toInt()
        }
    }
    return bytes
}

internal actual fun isCloseOnExec(number: Int): Boolean {
    val flags = fcntl(number, F_GETFD)
    check(flags >= 0) { "fcntl failed on $number" }
    return flags and FD_CLOEXEC != 0
}

@OptIn(ExperimentalAtomicApi::class)
internal actual fun pollerThreads(): Int = runningPollerThreads.load()
