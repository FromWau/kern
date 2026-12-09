@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.process

import kotlinx.cinterop.ExperimentalForeignApi
import platform.posix.fflush
import platform.posix.fputs
import platform.posix.stdout
import platform.windows.Sleep

/** The program [ShutdownMingwTest] sends console events to: installs a handler as `args[0]` says, says `ready`. */
fun shutdownChildMain(args: Array<String>) {
    when (args.single()) {
        "handle" -> install { request -> say("handled $request") }
        "stop" -> {
            val stop = installStop(exitCode = null)
            say("ready")
            // Bounded as the wait below is, so a lost event ends the child on its own.
            repeat(2_000) { if (!stop.requested) Sleep(10u) }
            say("job finished after ${stop.request}")
            return
        }
    }
    say("ready")
    // Long enough for any event to arrive, short enough that a lost one ends the child on its own.
    Sleep(20_000u)
    say("no event")
}

private fun say(line: String) {
    fputs("$line\n", stdout)
    fflush(stdout)
}
