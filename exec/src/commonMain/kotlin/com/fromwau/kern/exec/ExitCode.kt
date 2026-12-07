package com.fromwau.kern.exec

import com.fromwau.kern.host.signalExitCode

/** The shell's exit code: [exitStatus] for a normal exit, 128 plus [signal] for a death by it. One is non-null. */
internal fun exitCodeOf(exitStatus: Int?, signal: Int?): Int =
    exitStatus ?: signalExitCode(signal ?: 0)
