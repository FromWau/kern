@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.process

import com.fromwau.kern.process.probes.kern_process_test_handler
import com.fromwau.kern.process.probes.kern_process_test_limit_file_size
import com.fromwau.kern.process.probes.kern_process_test_set_siginfo
import com.fromwau.kern.result.errorOrNull
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.cstr
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.staticCFunction
import platform.posix.O_CREAT
import platform.posix.O_TRUNC
import platform.posix.O_WRONLY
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
import platform.posix.signal
import platform.posix.unlink
import platform.posix.usleep
import platform.posix.write

/** The program [WriteSignalsTest] runs: does what `args[0]` says and prints what happened. */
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
            val own = kern_process_test_handler(SIGPIPE)
            handle()
            say("pipe ${if (kern_process_test_handler(SIGPIPE) == own) "kept" else "replaced"}")
        }
        "own siginfo handler then handle" -> {
            check(kern_process_test_set_siginfo(SIGXFSZ, 0) == 0)
            val own = kern_process_test_handler(SIGXFSZ)
            handle()
            say("xfsz ${if (kern_process_test_handler(SIGXFSZ) == own) "kept" else "replaced"}")
        }
        "siginfo default then closed pipe" -> {
            check(kern_process_test_set_siginfo(SIGPIPE, 1) == 0)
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
    // No core file either, for the death by SIGXFSZ this may end in.
    check(kern_process_test_limit_file_size(1) == 0)
    val path = "/tmp/kern-process-xfsz-${getpid()}"
    val file = open(path, O_WRONLY or O_CREAT or O_TRUNC, 0x180)
    check(file >= 0)
    unlink(path)
    val written = write(file, "xy".cstr.ptr, 2u)
    val second = write(file, "z".cstr.ptr, 1u)
    say("write $written then $second errno $errno")
}

private fun disposition(signal: Int): String = when (kern_process_test_handler(signal)) {
    0L -> "default"
    1L -> "ignored"
    -1L -> error("the system does not say how signal $signal is handled")
    else -> "handler"
}
