@file:OptIn(ExperimentalForeignApi::class, ExperimentalAtomicApi::class, ExperimentalNativeApi::class)

package com.fromwau.kern.process

import com.fromwau.kern.host.reportUncaught
import com.fromwau.kern.process.failingsigaction.kern_process_test_fail_next_sigaction
import com.fromwau.kern.process.failingsigaction.kern_process_test_fail_next_sigaction_late
import com.fromwau.kern.process.failingsigaction.kern_process_test_held_write_fd
import com.fromwau.kern.process.failingsigaction.kern_process_test_release_late_write
import com.fromwau.kern.result.errorOrNull
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.experimental.ExperimentalNativeApi
import kotlin.native.setUnhandledExceptionHook
import kotlin.system.exitProcess
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.staticCFunction
import kotlinx.cinterop.usePinned
import platform.posix.F_GETFD
import platform.posix.O_CREAT
import platform.posix.O_RDWR
import platform.posix.O_TRUNC
import platform.posix.SEEK_END
import platform.posix.SIGINT
import platform.posix.SIGPIPE
import platform.posix.SIGTERM
import platform.posix.SIG_BLOCK
import platform.posix.SIG_DFL
import platform.posix.atexit
import platform.posix.close
import platform.posix.dup2
import platform.posix.fcntl
import platform.posix.fputs
import platform.posix.getpid
import platform.posix.lseek
import platform.posix.open
import platform.posix.pause
import platform.posix.pthread_self
import platform.posix.pthread_sigmask
import platform.posix.sigismember
import platform.posix.signal
import platform.posix.sigset_t
import platform.posix.sleep
import platform.posix.stdout
import platform.posix.unlink
import platform.posix.usleep
import platform.posix.write

private val mainThread = pthread_self()
private val handlerStarted = AtomicBoolean(false)
private val mainExiting = AtomicBoolean(false)

/** The program [ShutdownLinuxTest] signals: installs a handler as `args[0]` says, prints `ready`, then waits. */
fun shutdownChildMain(args: Array<String>) {
    when (args.single()) {
        "exit 300" -> {
            say("exiting")
            exit(300)
        }
        "handle" -> install { request -> say("handled $request on ${threadKind(request)}") }
        // Long enough for a second request to end the process first, short enough to print when it does not.
        "block" -> install { request ->
            say("handling $request")
            sleep(5u)
            say("rest of the handler")
        }
        "throw" -> install { error("the handler failed") }
        "throw exit 0" -> install(exitCode = 0) { error("the handler failed") }
        "throw, app hook" -> {
            setUnhandledExceptionHook { say("app hook saw ${it.message}") }
            install { error("the handler failed") }
        }
        "unprintable" -> install { throw Unprintable() }
        // The handler throws an exception that cannot be printed once main's exit is waiting for the handler.
        "unprintable during the exit of main" -> {
            handlerOutlastingMain { throw Unprintable() }
            exitProcess(3)
        }
        "main throws" -> {
            handlerOutlastingMain { say("handler finished") }
            say("main throws")
            error("main failed")
        }
        // A kern module reports a bug of its own it can hand to no caller through kern:host's reportUncaught.
        "app hook, kern bug during the handler" -> {
            setUnhandledExceptionHook { say("app hook saw ${it.message}") }
            install {
                val bug = IllegalStateException("a reader bug")
                reportUncaught(bug)
                say("handler finished")
            }
        }
        "main throws with no request" -> {
            install {}
            error("main failed")
        }
        "app hook" -> {
            setUnhandledExceptionHook { say("app hook saw ${it.message}") }
            install {}
            error("main failed")
        }
        "exit3" -> install { exitProcess(3) }
        // Set first, so the test does not depend on how its runner started this process; kern must leave it as it is.
        "handle, write to a closed pipe" -> {
            signal(SIGPIPE, SIG_DFL)
            install { request -> say("handled $request") }
            say("ready")
            say("writing")
            val _ = writeToAClosedPipe()
            say("the write returned")
            return
        }
        "handle exit 0" -> install(exitCode = 0) { request -> say("handled $request") }
        "block exit 0" -> install(exitCode = 0) { request ->
            say("handling $request")
            pause()
        }
        // Main exits while the handler runs, and the handler finishes only once that exit has started.
        "main exits 3" -> {
            handlerOutlastingMain(exitCode = 5) { say("handler finished") }
            say("main exits 3")
            exitProcess(3)
        }
        "stop" -> {
            stopLoop(exitCode = null)
            return
        }
        "stop exit 0" -> {
            stopLoop(exitCode = 0)
            return
        }
        // Each writes a line through C stdio's buffer, which only the exit flushes when stdout is a pipe.
        "handle, buffered" -> install { request -> sayBuffered("handled $request") }
        "stop, buffered" -> {
            val stop = awaitStopRequest(exitCode = null)
            sayBuffered("job finished after ${stop.request}")
            return
        }
        "stop exit 0, buffered" -> {
            val stop = awaitStopRequest(exitCode = 0)
            sayBuffered("job finished after ${stop.request}")
            return
        }
        "stop then exit 7" -> {
            stopLoop(exitCode = null)
            exitProcess(7)
        }
        "stop, atexit" -> {
            val stop = installStop(exitCode = null)
            check(atexit(staticCFunction(::sayAtExit)) == 0) { "atexit failed" }
            say("ready")
            while (!stop.requested) usleep(10_000u)
            return
        }
        // Long enough for a second request to end the process first, short enough to print when it does not.
        "stop, slow job" -> {
            awaitStopRequest(exitCode = null)
            say("stop requested")
            sleep(5u)
            say("rest of the job")
            return
        }
        "stop, main throws" -> {
            awaitStopRequest(exitCode = null)
            error("main failed")
        }
        "stop then handler" -> {
            say("${stopOnShutdownRequest().errorOrNull()}")
            say("${onShutdownRequest {}.errorOrNull()}")
            return
        }
        "handler then stop" -> {
            say("${onShutdownRequest {}.errorOrNull()}")
            say("${systemShutdownSource().stopOnShutdownRequest().errorOrNull()}")
            return
        }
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
        "twice" -> {
            say("${onShutdownRequest {}.errorOrNull()}")
            say("${systemShutdownSource().onShutdownRequest {}.errorOrNull()}")
            return
        }
        "sleep" -> {
            install { request -> say("handled $request") }
            say("ready")
            sleep(60u)
            say("main returned")
            return
        }
        // Main returns while the handler runs, and the handler finishes only once main has started exiting.
        "main returns" -> {
            handlerOutlastingMain { say("handler finished") }
            say("main returned")
            return
        }
    }
    say("ready")
    while (true) pause()
}

/** Installs a handler that runs [finish] only once main has started exiting, and returns once a request started it. */
private fun handlerOutlastingMain(
    exitCode: Int? = null,
    finish: () -> Unit,
) {
    install(exitCode) {
        handlerStarted.store(true)
        while (!mainExiting.load()) {
            // Spins until the atexit hook below has run.
        }
        finish()
    }
    check(atexit(staticCFunction(::markMainExiting)) == 0) { "atexit failed" }
    say("ready")
    while (!handlerStarted.load()) {
        // Spins until the request has started the handler.
    }
}

/** Installs a stop, says `ready`, and polls it until a request arrives. */
@IgnorableReturnValue
private fun awaitStopRequest(exitCode: Int?): ShutdownStop {
    val stop = installStop(exitCode)
    say("ready")
    while (!stop.requested) usleep(10_000u)
    return stop
}

/** Polls the stop until a request arrives, then finishes its job. */
private fun stopLoop(exitCode: Int?) {
    val stop = awaitStopRequest(exitCode)
    say("job finished after ${stop.request}")
}

private fun sayAtExit() {
    say("atexit ran")
}

private fun markMainExiting() {
    mainExiting.store(true)
}

/** `main` or `other` thread, and whether [request]'s signal is blocked here, as it is inside its own handler. */
private fun threadKind(request: ShutdownRequest): String = memScoped {
    val mask = alloc<sigset_t>()
    pthread_sigmask(SIG_BLOCK, null, mask.ptr)
    val thread = if (pthread_self() == mainThread) "main" else "other"
    val blocked = if (sigismember(mask.ptr, request.signal) == 1) "blocked" else "unblocked"
    "$thread thread, signal $blocked"
}

/** Writes [line] into C stdio's buffer for stdout, without flushing it. */
private fun sayBuffered(line: String) {
    check(fputs("$line\n", stdout) >= 0) { "cannot buffer \"$line\"" }
}

/** Writes [line] to stdout unbuffered, so the parent sees it at once, failing when it cannot. */
internal fun say(line: String) {
    val bytes = "$line\n".encodeToByteArray()
    bytes.usePinned { pinned ->
        check(write(1, pinned.addressOf(0), bytes.size.convert()) == bytes.size.toLong()) { "cannot write \"$line\"" }
    }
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
