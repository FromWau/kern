@file:OptIn(ExperimentalForeignApi::class, ObsoleteWorkersApi::class)

package com.fromwau.kern.terminal

import kotlin.native.concurrent.ObsoleteWorkersApi
import kotlin.native.concurrent.TransferMode
import kotlin.native.concurrent.Worker
import kotlin.system.exitProcess
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import platform.posix.POLLOUT
import platform.posix.dup2
import platform.posix.poll
import platform.posix.pollfd
import platform.posix.usleep

/** How [stuckPipeChild] ends itself. */
internal const val BY_RETURN = "return"
internal const val BY_EXIT = "exit"

/** What [stuckPipeChild] exits with when nothing kept it from calling `exitProcess`. */
internal const val STUCK_EXIT_CODE = 3

/**
 * Has another thread write to [stream], a pipe that is open and never read, until that write is stuck, then ends the
 * program as [end] says. The program holds the reading end itself, so no write can fail.
 */
internal fun stuckPipeChild(
    stream: Stream,
    end: String,
) {
    val fd = if (stream == Stream.Out) 1 else 2
    (val writingEnd = writer) = openPipe()
    check(dup2(writingEnd, fd) == fd) { "dup2 failed" }
    val _ = Worker.start().execute(TransferMode.SAFE, { stream }) { stuck ->
        val terminal = defaultTerminal()
        while (true) if (stuck == Stream.Out) terminal.out("a line of text\n") else terminal.err("a line of text\n")
    }
    // Full at two looks a while apart: nobody reads, so the thread is inside its write by then.
    do {
        while (isWritable(fd)) usleep(10_000u)
        usleep(200_000u)
    } while (isWritable(fd))
    if (end == BY_EXIT) exitProcess(STUCK_EXIT_CODE)
}

private fun isWritable(fd: Int): Boolean = memScoped {
    val asked = alloc<pollfd>()
    asked.fd = fd
    asked.events = POLLOUT.convert()
    poll(asked.ptr, 1u, 0) == 1
}
