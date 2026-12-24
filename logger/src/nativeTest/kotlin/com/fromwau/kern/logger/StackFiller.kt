package com.fromwau.kern.logger

import kotlinx.cinterop.ExperimentalForeignApi
import platform.posix.getenv
import kotlin.test.Test

/** Set for a run of this test binary that is to fill its stack. */
internal const val FILLS_STACK = "KERN_LOGGER_FILLS_STACK"

/** What such a run answers when a `catch` ran on the full stack, which no other end of a process does. */
internal const val CAUGHT = 47

/** Fills its stack in a process of its own, for the test of each host that says how such a process ends. */
class StackFiller {
    private fun recurse(depth: Long): Long = try {
        recurse(depth + 1) + 1
    } catch (_: Throwable) {
        exitCaught()
    }

    private fun exitCaught(): Long {
        platform.posix.exit(CAUGHT)
        return 0
    }

    @OptIn(ExperimentalForeignApi::class)
    @Test
    fun `fills its stack where it is asked to`() {
        if (getenv(FILLS_STACK) != null) println(recurse(0))
    }
}
