package com.fromwau.kern.logger

import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Ok
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption.APPEND
import java.nio.file.StandardOpenOption.CREATE
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.io.path.deleteIfExists
import kotlin.io.path.readLines
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.time.measureTimedValue

/** A sink's own calls never see an interrupt of the thread that closes the logger. */
class InterruptedCloseJvmTest {
    private val logger = testLogger()
    private val log = logger.tag("app")
    private val file: Path = Files.createTempFile("kern-logger", ".log")
    private val release = CountDownLatch(1)

    @AfterTest
    fun cleanup() {
        val _ = Thread.interrupted()
        release.countDown()
        logger.removeAll()
        val _ = file.deleteIfExists()
    }

    /** Writes through a channel, which an interrupted thread cannot: it closes the channel and throws. */
    private inner class ChannelSink(
        override val name: String = "channel",
        private val onWrite: (LogEntry) -> Unit = {},
        private val footer: String? = "footer",
    ) : LogSink {
        override fun write(entry: LogEntry, config: SinkConfig): EmptyResult<SinkError> {
            onWrite(entry)
            append(entry.message)
            return Ok(Unit)
        }

        override fun close(): EmptyResult<SinkError> {
            footer?.let(::append)
            return Ok(Unit)
        }

        private fun append(line: String) = FileChannel.open(file, CREATE, APPEND).use { channel ->
            val _ = channel.write(ByteBuffer.wrap("$line\n".encodeToByteArray()))
        }
    }

    private fun <T> interrupted(block: () -> T): T {
        Thread.currentThread().interrupt()
        return block().also { assertTrue(Thread.interrupted(), "the thread's interrupt was cleared") }
    }

    @Test
    fun `closing the logger on an interrupted thread lets a sink write its footer`() {
        val _ = logger.addOrFail(ChannelSink())
        log.i { "line" }

        assertEquals(Ok(Unit), interrupted { logger.close() })
        assertEquals(listOf("line", "footer"), file.readLines())
    }

    @Test
    fun `closing one sink on an interrupted thread lets it write its footer`() {
        val installed = logger.addOrFail(ChannelSink())
        log.i { "line" }

        assertEquals(Ok(Unit), interrupted { installed.close() })
        assertEquals(listOf("line", "footer"), file.readLines())
    }

    @Test
    fun `a sink that waits for its own executor in close can do so on an interrupted thread`() {
        val written = CopyOnWriteArrayList<String>()
        val executor = Executors.newSingleThreadExecutor()
        val sink = object : LogSink {
            override val name = "executor"

            override fun write(entry: LogEntry, config: SinkConfig): EmptyResult<SinkError> {
                executor.execute {
                    Thread.sleep(20)
                    written += entry.message
                }
                return Ok(Unit)
            }

            override fun close(): EmptyResult<SinkError> {
                executor.shutdown()
                assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS))
                return Ok(Unit)
            }
        }
        val _ = logger.addOrFail(sink)
        repeat(10) { log.i { "line $it" } }

        assertEquals(Ok(Unit), interrupted { logger.close() })
        assertEquals(List(10) { "line $it" }, written.toList())
    }

    @Test
    fun `a close on an interrupted thread writes the warning for dropped entries`() {
        val sink = ChannelSink(
            onWrite = { if (it.message == "line") reportDroppedBySink(3, Instant.DISTANT_PAST, Instant.DISTANT_PAST) },
            footer = null,
        )
        val installed = logger.addOrFail(sink)
        log.i { "line" }

        val closed = interrupted { logger.close() }

        assertEquals(installed.closeFailed(SinkError.Lost(3)), closed)
        assertEquals(2, file.readLines().size)
        assertTrue(file.readLines().last().startsWith("dropped 3 entries"), "${file.readLines()}")
    }

    @Test
    fun `an interrupt that arrives while the logger waits for the queue does not reach the sink's close`() {
        val writing = CountDownLatch(1)
        val sink = ChannelSink(
            onWrite = {
                writing.countDown()
                val _ = release.await(10, TimeUnit.SECONDS)
            },
        )
        val _ = logger.addOrFail(sink)
        log.i { "line" }
        assertTrue(writing.await(5, TimeUnit.SECONDS))
        val closing = Thread.currentThread()
        val interrupting = thread {
            Thread.sleep(100)
            closing.interrupt()
            Thread.sleep(50)
            release.countDown()
        }

        val closed = logger.close()

        assertTrue(Thread.interrupted(), "the thread's interrupt was cleared")
        interrupting.join()
        assertEquals(Ok(Unit), closed)
        assertEquals(listOf("line", "footer"), file.readLines())
    }

    /** A sink whose close hangs until [release], or until an interrupt. */
    private fun hangingClose() = BatchRecorder(
        name = "hangs",
        onClose = { val _ = release.await(5, TimeUnit.SECONDS) },
    )

    @Test
    fun `a close interrupted before and all the while a sink's close hangs ends at its timeout`() {
        val installed = logger.addOrFail(hangingClose())
        val _ = logger.addOrFail(ChannelSink())
        val closer = Thread.currentThread()
        val done = AtomicBoolean(false)
        val interrupting = thread {
            while (!done.get()) {
                closer.interrupt()
                Thread.sleep(20)
            }
        }

        (val closed = value, val took = duration) = measureTimedValue { logger.close(300.milliseconds) }
        val keptInterrupt = Thread.interrupted()
        done.set(true)
        // A join here could be interrupted itself.
        while (interrupting.isAlive) Thread.onSpinWait()

        assertTrue(keptInterrupt, "the thread's interrupt was cleared")
        assertEquals(installed.closeFailed(SinkError.TimedOut(0)), closed)
        assertEquals(listOf("footer"), file.readLines())
        assertTrue(took in 250.milliseconds..2.seconds, "the close took $took")
    }

    @Test
    fun `no call into a sink runs on the thread that closes the logger`() {
        val threads = CopyOnWriteArrayList<Thread>()
        val sink = BatchRecorder(
            onBatch = { threads += Thread.currentThread() },
            onClose = { threads += Thread.currentThread() },
        )
        val installed = logger.addOrFail(sink)
        log.i { "line" }

        assertEquals(Ok(Unit), logger.close())
        assertEquals(Ok(Unit), installed.close())

        assertEquals(3, threads.size)
        assertFalse(Thread.currentThread() in threads)
    }
}
