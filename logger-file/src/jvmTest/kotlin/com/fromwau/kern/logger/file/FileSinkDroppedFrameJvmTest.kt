package com.fromwau.kern.logger.file

import com.fromwau.kern.logger.LogEntry
import com.fromwau.kern.logger.LogLevel
import com.fromwau.kern.logger.SinkConfig
import com.fromwau.kern.path.Path
import com.fromwau.kern.test.support.DROPPED_FRAME_ARGS
import com.fromwau.kern.test.support.DroppedFrames
import com.fromwau.kern.test.support.javaCommand
import com.fromwau.kern.test.support.runToEnd
import java.io.File
import kotlin.concurrent.thread
import kotlin.system.exitProcess
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/** Ends a write of a [FileSink] with none of its `finally` blocks run, and prints whether another thread can write. */
internal object DroppedWriteProgram {
    /** Stands still. A write asks it first of all under the sink's lock, in the method that holds it. */
    private object Time : TimeSource, TimeMark {
        override fun markNow(): TimeMark = this

        override fun plus(duration: Duration): TimeMark = this

        override fun elapsedNow(): Duration {
            DroppedFrames.trap(this)
            return (-1).seconds
        }
    }

    @JvmStatic
    fun main(args: Array<String>) {
        val sink = FileSink(Path(args.single()))
        val entries = listOf(LogEntry(Clock.System.now(), "app", LogLevel.INFO, "line"))
        sink.timeSource = Time
        repeat(3) {
            repeat(100_000) { val _ = sink.writeBatch(entries, SinkConfig()) }
            // The JIT compiles beside this.
            Thread.sleep(300)
        }
        val _ = DroppedFrames.endOne { val _ = sink.writeBatch(entries, SinkConfig()) }
        val hasEnded = DroppedFrames.hasEnded
        val other = thread(isDaemon = true) { val _ = sink.writeBatch(entries, SinkConfig()) }
        other.join(5_000)
        println("ended $hasEnded, ${if (other.isAlive) "taken" else "free"}")
        exitProcess(0)
    }
}

class FileSinkDroppedFrameJvmTest {
    @Test
    fun `another thread can write after a full heap ended a write without its finally`() {
        val file = File.createTempFile("kern-dropped", ".log")
        try {
            val arguments = DROPPED_FRAME_ARGS + "-Xmx64m"

            val ended = runToEnd(javaCommand(DroppedWriteProgram::class, file.path, jvmArgs = arguments))

            assertEquals("ended true, free", ended.output.trim().lines().last())
        } finally {
            val _ = file.delete()
        }
    }
}
