package com.fromwau.kern.terminal

import android.system.Os
import android.system.OsConstants
import java.io.FileDescriptor
import kotlin.test.Test
import kotlin.test.assertEquals

class StreamProbesAndroidTest {
    // The one test of this process that swaps a standard stream; each is put back at once.
    @Test
    fun `each standard stream is asked on its own whether it is a terminal`() {
        val pseudoTerminal = Os.open("/dev/ptmx", OsConstants.O_RDWR or OsConstants.O_NOCTTY, 0)
        val nothing = Os.open("/dev/null", OsConstants.O_RDWR, 0)
        val streams = listOf(FileDescriptor.`in`, FileDescriptor.out, FileDescriptor.err)
        val before = streams.map(Os::dup)
        try {
            val answers = streams.map { terminal ->
                streams.forEach { stream ->
                    val _ = Os.dup2(if (stream === terminal) pseudoTerminal else nothing, stream.number())
                }
                platformIo().let { listOf(it.inIsTty(), it.isTty(), it.errIsTty()) }
            }
            assertEquals(
                listOf(listOf(true, false, false), listOf(false, true, false), listOf(false, false, true)),
                answers,
            )
        } finally {
            streams.zip(before).forEach { (val stream = first, val original = second) ->
                val _ = Os.dup2(original, stream.number())
                Os.close(original)
            }
            Os.close(pseudoTerminal)
            Os.close(nothing)
        }
    }

    // Not 0 to 2: Java holds copies of them in a process forked from the zygote.
    private fun FileDescriptor.number(): Int = FileDescriptor::class.java.getMethod("getInt$").invoke(this) as Int
}
