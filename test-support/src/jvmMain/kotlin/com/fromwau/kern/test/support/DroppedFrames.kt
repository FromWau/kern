@file:OptIn(ExperimentalAtomicApi::class)

package com.fromwau.kern.test.support

import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi

/** What the JVM throws where it ends a method with none of its `finally` and `catch` blocks run. */
public const val DROPPED_FRAME: String = "failed reallocation of scalar replaced objects"

/** What the JVM of a program that calls [DroppedFrames.trap] needs. */
public val DROPPED_FRAME_ARGS: List<String> = listOf(
    "-XX:CompileCommand=quiet",
    "-XX:CompileCommand=dontinline,com.fromwau.kern.test.support.DroppedFrames::fillIfAsked",
)

/** How long the thread that is to fill the heap may take to get there. */
private const val MOST_WAIT_NANOS = 20_000_000_000

/** Has the JVM end one method with none of its `finally` and `catch` blocks run, as it can on a full heap. */
public object DroppedFrames {
    private class Left(val value: Any?, val number: Long)

    private var isAsked: Boolean = false

    private var isRare: Boolean = false

    private var rareCalls: Long = 0

    private var kept: Any? = null

    private val heap = AtomicReference<Any?>(null)

    /** Whether the heap was filled and the method around the [trap] then ended, until the next [trap]. */
    public val hasEnded: Boolean
        get() = !isAsked && isRare && rareCalls == 0L

    /**
     * Does nothing until it is asked to end the compiled method around it. Then it fills the heap and needs an object
     * the JIT has left out so far. To be called often before that, so that the JIT leaves it out.
     */
    @JvmStatic
    public fun trap(value: Any?) {
        val left = Left(value, rareCalls)
        fillIfAsked()
        if (isRare) {
            kept = left
            rareCalls++
        }
        rareCalls += left.number
    }

    @JvmStatic
    public fun fillIfAsked() {
        if (!isAsked) return
        isAsked = false
        var held: Array<Any?>? = null
        var size = 1 shl 20
        while (true) {
            try {
                held = if (size >= 16) arrayOf(held, ByteArray(size)) else arrayOf(held)
            } catch (_: OutOfMemoryError) {
                if (size < 16) break
                size /= 4
            }
        }
        heap.store(held)
        isRare = true
    }

    /** Runs [block], in which a [trap] ends the method around it, and frees the heap. Returns what reached this. */
    public fun endOne(block: () -> Unit): Throwable? {
        // The clock's first use can need memory, which there is none of once the heap is full.
        val end = System.nanoTime() + MOST_WAIT_NANOS
        isAsked = true
        // No runCatching, as that makes an object of its own on the full heap.
        val thrown = try {
            block()
            null
        } catch (e: Throwable) {
            e
        }
        // The method that ends may be one on another thread, which gets there late on a busy machine and would then fill
        // the heap after this freed it.
        while (heap.load() == null && System.nanoTime() < end) Thread.sleep(1)
        Thread.sleep(500)
        heap.store(null)
        System.gc()
        return thrown
    }
}
