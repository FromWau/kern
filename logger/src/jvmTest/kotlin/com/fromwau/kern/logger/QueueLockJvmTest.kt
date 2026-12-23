package com.fromwau.kern.logger

import kotlin.concurrent.thread
import kotlin.system.exitProcess
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds

private const val DROPPED = "failed reallocation of scalar replaced objects"

/**
 * Fails inside a [QueueLock] the way the JVM does on a full heap where the JIT had left out an object and must make it
 * after all: the method ends with none of its `finally` blocks run.
 */
internal object DroppedFrameProgram {
    private class Kept(val lock: Any, val number: Long)

    private val lock = QueueLock()

    @JvmField
    var isRare: Boolean = false

    @JvmField
    var kept: Any? = null

    @JvmField
    var rareCalls: Long = 0

    @JvmStatic
    fun underLock(number: Long): Long = lock.withLock {
        val left = Kept(lock, number)
        // Never taken while the JIT watches, so it compiles neither this nor the object only this needs.
        if (isRare) {
            kept = left
            rareCalls++
        }
        left.number + rareCalls
    }

    /** Returns what keeps the heap full. */
    private fun fillHeap(): Any? {
        var held: Array<Any?>? = null
        var size = 1 shl 20
        while (size >= 16) {
            try {
                held = arrayOf(held, ByteArray(size))
            } catch (_: OutOfMemoryError) {
                size /= 4
            }
        }
        while (true) {
            try {
                held = arrayOf(held)
            } catch (_: OutOfMemoryError) {
                return held
            }
        }
    }

    @JvmStatic
    fun main(args: Array<String>) {
        var sum = 0L
        repeat(2_000_000) { sum += underLock(it.toLong()) }
        // The JIT compiles beside this.
        Thread.sleep(500)
        repeat(2_000_000) { sum += underLock(it.toLong()) }
        var full = fillHeap()
        isRare = true
        val thrown = try {
            sum += underLock(1)
            null
        } catch (e: OutOfMemoryError) {
            e
        }
        val wasFull = full != null
        full = null
        val other = thread(isDaemon = true) { lock.withLock { rareCalls++ } }
        other.join(5_000)
        println("$wasFull, ${thrown?.message?.substringAfter(": ")}, ${if (other.isAlive) "taken" else "free"}")
        exitProcess(if (sum == 0L) 1 else 0)
    }
}

class QueueLockJvmTest {
    @Test
    fun `the lock is given back where a full heap ends a method without its finally`() {
        val program = listOf(DroppedFrameProgram::class.java.name)

        val output = outputsOf(listOf(program), heap = "64m", limit = 60.seconds, withStandardError = false).single()

        assertEquals("true, $DROPPED, free", output?.trim())
    }
}
