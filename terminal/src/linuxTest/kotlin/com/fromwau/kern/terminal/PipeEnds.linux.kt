@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.terminal

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import platform.posix.pipe

/** The two ends of a pipe: what is written to [writer] is read from [reader]. */
internal data class PipeEnds(val reader: Int, val writer: Int)

internal fun openPipe(): PipeEnds = memScoped {
    val ends = allocArray<IntVar>(2)
    check(pipe(ends) == 0)
    PipeEnds(reader = ends[0], writer = ends[1])
}
