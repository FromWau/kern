package com.fromwau.kern.test.support

import kotlin.time.Duration

// macOS has no timeout command. An alarm outlives exec, and its signal ends the program by default.
internal actual fun limitCommand(limit: Duration): String {
    val seconds = limit.inWholeSeconds.coerceAtLeast(1)
    return "/usr/bin/perl -e 'alarm shift; exec @ARGV' $seconds"
}
