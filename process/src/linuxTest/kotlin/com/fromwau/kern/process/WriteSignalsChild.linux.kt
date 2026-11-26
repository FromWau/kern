@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.process

import com.fromwau.kern.result.errorOrNull
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.cstr
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.staticCFunction
import platform.linux.RLIMIT_CORE
import platform.linux.RLIMIT_FSIZE
import platform.linux.rlimit
import platform.linux.setrlimit
import platform.posix.O_CREAT
import platform.posix.O_TRUNC
import platform.posix.O_WRONLY
import platform.posix.SA_SIGINFO
import platform.posix.SIGINT
import platform.posix.SIGPIPE
import platform.posix.SIGXFSZ
import platform.posix.SIG_DFL
import platform.posix.SIG_IGN
import platform.posix.close
import platform.posix.errno
import platform.posix.execl
import platform.posix.getpid
import platform.posix.open
import platform.posix.pipe
import platform.posix.raise
import platform.posix.sigaction
import platform.posix.sigemptyset
import platform.posix.siginfo_t
import platform.posix.signal
import platform.posix.unlink
import platform.posix.usleep
import platform.posix.write

/** The program [WriteSignalsLinuxTest] runs: does what `args[0]` says and prints what happened. */
fun writeSignalsChildMain(args: Array<String>) {
    // Set either way, so a test does not depend on how its runner started it; a mode that needs an ignore sets one.
    signal(SIGPIPE, SIG_DFL)
    signal(SIGXFSZ, SIG_DFL)
    say("start pipe=${disposition(SIGPIPE)} xfsz=${disposition(SIGXFSZ)}")
    when (args.single()) {
        "closed pipe" -> say(writeToAClosedPipe())
        "handle then closed pipe" -> {
            handle()
            say(writeToAClosedPipe())
        }
        "file too big" -> writePastLimit()
        "handle then file too big" -> {
            handle()
            writePastLimit()
        }
        "ignore then handle" -> {
            signal(SIGPIPE, SIG_IGN)
            handle()
            say("after pipe=${disposition(SIGPIPE)} xfsz=${disposition(SIGXFSZ)}")
        }
        "ignore then handle then exec" -> {
            signal(SIGPIPE, SIG_IGN)
            handle()
            execl("/bin/sh", "sh", "-c", "kill -PIPE \$\$; echo survived", null)
            say("exec failed $errno")
        }
        "handle then exec" -> {
            handle()
            // The program started gets SIGPIPE at its default: it dies by its own SIGPIPE.
            execl("/bin/sh", "sh", "-c", "kill -PIPE \$\$; echo survived", null)
            say("exec failed $errno")
        }
        "handle then end" -> {
            handle()
            say("end ${endByBrokenPipe()}")
        }
        "stop interrupted then end" -> {
            say("stop ${stopOnShutdownRequest().errorOrNull() ?: "ok"}")
            raise(SIGINT)
            say("end ${endByBrokenPipe()}")
        }
        "handler interrupted then end" -> {
            say("install ${onShutdownRequest { usleep(300_000u); say("handler done") }.errorOrNull() ?: "ok"}")
            raise(SIGINT)
            say("end ${endByBrokenPipe()}")
        }
        "handler ends by broken pipe" -> {
            say("install ${onShutdownRequest { say("end ${endByBrokenPipe()}") }.errorOrNull() ?: "ok"}")
            raise(SIGINT)
            usleep(5_000_000u)
        }
        "handle twice" -> {
            handle()
            handle()
        }
        "own handler then handle" -> {
            signal(SIGPIPE, staticCFunction { _: Int -> })
            val own = handlerAddress(SIGPIPE)
            handle()
            say("pipe ${if (handlerAddress(SIGPIPE) == own) "kept" else "replaced"}")
        }
        "own siginfo handler then handle" -> memScoped {
            val action = alloc<sigaction>()
            sigemptyset(action.sa_mask.ptr)
            action.sa_flags = SA_SIGINFO
            action.__sigaction_handler.sa_sigaction =
                staticCFunction { _: Int, _: CPointer<siginfo_t>?, _: COpaquePointer? -> }
            check(sigaction(SIGXFSZ, action.ptr, null) == 0)
            val own = handlerAddress(SIGXFSZ)
            handle()
            say("xfsz ${if (handlerAddress(SIGXFSZ) == own) "kept" else "replaced"}")
        }
        "siginfo default then closed pipe" -> {
            memScoped {
                val action = alloc<sigaction>()
                sigemptyset(action.sa_mask.ptr)
                action.sa_flags = SA_SIGINFO
                action.__sigaction_handler.sa_sigaction = null
                check(sigaction(SIGPIPE, action.ptr, null) == 0)
            }
            handle()
            say(writeToAClosedPipe())
        }
        "ignore then end" -> {
            signal(SIGPIPE, SIG_IGN)
            say("end ${endByBrokenPipe()}")
        }
        else -> say("unknown mode")
    }
}

private fun handle() {
    say("handle ${handleWriteSignals().errorOrNull() ?: "ok"}")
    say("handled pipe=${disposition(SIGPIPE)} xfsz=${disposition(SIGXFSZ)}")
}

/** Writes a byte to a pipe whose reader is gone, and answers what `write` returned and the errno after it. */
internal fun writeToAClosedPipe(): String = memScoped {
    val fds = allocArray<IntVar>(2)
    check(pipe(fds) == 0)
    check(close(fds[0]) == 0)
    val written = write(fds[1], "x".cstr.ptr, 1u)
    "write $written errno $errno"
}

private fun writePastLimit() = memScoped {
    // No core file for the death by SIGXFSZ this may end in.
    val noCore = alloc<rlimit>()
    check(setrlimit(RLIMIT_CORE, noCore.ptr) == 0)
    val limit = alloc<rlimit>()
    limit.rlim_cur = 1u
    limit.rlim_max = 1u
    check(setrlimit(RLIMIT_FSIZE, limit.ptr) == 0)
    val path = "/tmp/kern-process-xfsz-${getpid()}"
    val file = open(path, O_WRONLY or O_CREAT or O_TRUNC, 0x180)
    check(file >= 0)
    unlink(path)
    val written = write(file, "xy".cstr.ptr, 2u)
    val second = write(file, "z".cstr.ptr, 1u)
    say("write $written then $second errno $errno")
}

private fun disposition(signal: Int): String = memScoped {
    val current = alloc<sigaction>()
    check(sigaction(signal, null, current.ptr) == 0)
    when (current.__sigaction_handler.sa_handler) {
        SIG_DFL -> "default"
        SIG_IGN -> "ignored"
        else -> "handler"
    }
}

/** The address of [signal]'s handler, a one-argument or a three-argument one alike. */
private fun handlerAddress(signal: Int): Long = memScoped {
    val current = alloc<sigaction>()
    check(sigaction(signal, null, current.ptr) == 0)
    current.__sigaction_handler.sa_handler?.rawValue?.toLong() ?: 0L
}
