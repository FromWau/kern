package com.fromwau.kern.fs.coroutines

// A thread blocked in a system wait cannot be interrupted, on Kotlin/Native nor in a native call from the JVM, so a
// wait is cut into slices this long, between which a cancelled or closed watch is let go.
internal const val WAIT_SLICE_MILLIS: Int = 250

/** How long a watch told of every move on the way waits before it looks again, for what no event tells, as a mount. */
internal const val IDLE_RECHECK_MILLIS: Int = 5_000
