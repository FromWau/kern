package com.fromwau.kern.logger

import com.fromwau.kern.test.support.DROPPED_FRAME
import com.fromwau.kern.test.support.DROPPED_FRAME_ARGS
import com.fromwau.kern.test.support.DroppedFrames
import kotlin.concurrent.thread
import kotlin.system.exitProcess
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds

/** Ends a method that holds a [QueueLock] with none of its `finally` blocks run, and prints whether it is free then. */
internal object DroppedLockFrameProgram {
    private val lock = QueueLock()

    @JvmStatic
    fun underLock() = lock.withLock { DroppedFrames.trap(lock) }

    @JvmStatic
    fun main(args: Array<String>) {
        repeat(3) {
            repeat(1_000_000) { underLock() }
            // The JIT compiles beside this.
            Thread.sleep(300)
        }
        val thrown = DroppedFrames.endOne { underLock() }
        val other = thread(isDaemon = true) { lock.withLock {} }
        other.join(5_000)
        println("${thrown?.message?.substringAfter(": ")}, ${if (other.isAlive) "taken" else "free"}")
        exitProcess(0)
    }
}

class QueueLockJvmTest {
    @Test
    fun `the lock is given back where a full heap ends a method without its finally`() {
        val program = listOf(DroppedLockFrameProgram::class.java.name)

        val output = outputsOf(
            listOf(program),
            heap = "64m",
            limit = 60.seconds,
            withStandardError = false,
            jvmArgs = DROPPED_FRAME_ARGS,
        ).single()

        assertEquals("$DROPPED_FRAME, free", output?.trim())
    }
}
