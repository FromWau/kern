@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.process

import com.fromwau.kern.process.failingsigaction.kern_process_test_fail_next_sigaction
import com.fromwau.kern.process.failingsigaction.kern_process_test_fail_next_sigaction_late
import com.fromwau.kern.process.failingsigaction.kern_process_test_held_write_fd
import com.fromwau.kern.process.failingsigaction.kern_process_test_release_late_write
import com.fromwau.kern.result.errorOrNull
import kotlinx.cinterop.ExperimentalForeignApi
import platform.posix.F_GETFD
import platform.posix.O_CREAT
import platform.posix.O_RDWR
import platform.posix.O_TRUNC
import platform.posix.SEEK_END
import platform.posix.SIGINT
import platform.posix.SIGTERM
import platform.posix.close
import platform.posix.dup2
import platform.posix.fcntl
import platform.posix.getpid
import platform.posix.lseek
import platform.posix.open
import platform.posix.pause
import platform.posix.unlink
import platform.posix.usleep

/** The program [FailedInstallLinuxTest] signals: fails an install as `args[0]` says, and may then install and wait. */
fun failedInstallChildMain(args: Array<String>) {
    when (args.single()) {
        // An interrupt arrives while installing the terminate's handler fails.
        "failed install with an interrupt" -> {
            kern_process_test_fail_next_sigaction(SIGTERM, SIGINT)
            say("${onShutdownRequest { say("handled during the failed install") }.errorOrNull()}")
            // Long enough for a handler the interrupt wrongly started to run.
            usleep(200_000u)
            say("main returned")
            return
        }
        "failed install with an interrupt, then handle" -> {
            kern_process_test_fail_next_sigaction(SIGTERM, SIGINT)
            say("${onShutdownRequest { say("handled during the failed install") }.errorOrNull()}")
            usleep(200_000u)
            install { request -> say("handled $request") }
        }
        // An interrupt's handler on another thread is still writing when the failed install rolls back, and a file
        // opened meanwhile may take the number of any descriptor the rollback closed.
        "failed install with a late handler" -> {
            failedInstallWithALateHandler()
            say("main returned")
            return
        }
        "failed install with a late handler, then handle" -> {
            failedInstallWithALateHandler()
            install { request -> say("handled $request") }
        }
    }
    say("ready")
    while (true) pause()
}

/** Fails an install while an interrupt's handler is held in its write, then says how many bytes it put in a file. */
private fun failedInstallWithALateHandler() {
    kern_process_test_fail_next_sigaction_late(SIGTERM, SIGINT)
    say("${onShutdownRequest { say("handled during the failed install") }.errorOrNull()}")
    val held = kern_process_test_held_write_fd()
    val file = "/tmp/kern-late-write-${getpid()}"
    val opened = open(file, O_RDWR or O_CREAT or O_TRUNC, 0x180)
    // Where the rollback closed the held descriptor, a file opened by any thread may get its number.
    val reused = held >= 0 && fcntl(held, F_GETFD) == -1 && dup2(opened, held) == held
    kern_process_test_release_late_write()
    say("held a write: ${held >= 0}, stray bytes: ${lseek(opened, 0, SEEK_END)}")
    if (reused && held != opened) close(held)
    close(opened)
    unlink(file)
}
