package com.fromwau.kern.logger

import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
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
import kotlin.concurrent.thread
import kotlin.io.path.deleteIfExists
import kotlin.io.path.readLines
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.time.measureTimedValue

/** What a sink's own calls see of an interrupt when an interrupted thread closes the logger. */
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

    /** Closes [close] on this thread and interrupts it once the sink's own close has begun. */
    private fun closeInterruptedDuring(closing: CountDownLatch, close: () -> EmptyResult<CloseError>) =
        measureTimedValue {
            val closer = Thread.currentThread()
            val interrupting = thread {
                val _ = closing.await(5, TimeUnit.SECONDS)
                closer.interrupt()
            }
            close().also { while (interrupting.isAlive) Thread.onSpinWait() }
        }

    @Test
    fun `an interrupt that arrives while a sink's close blocks reaches it and is kept`() {
        val closing = CountDownLatch(1)
        val installed = logger.addOrFail(
            BatchRecorder(
                name = "hangs",
                onClose = {
                    closing.countDown()
                    val _ = release.await(20, TimeUnit.SECONDS)
                },
            ),
        )

        (val closed = value, val took = duration) = closeInterruptedDuring(closing) { installed.close() }

        assertTrue(Thread.interrupted(), "the thread's interrupt was cleared")
        assertTrue(took < 5.seconds, "the close hung for $took")
        val error = assertIs<Err<CloseError>>(closed).error.errors.getValue("hangs").single()
        assertIs<InterruptedException>(assertIs<Thrown>(assertIs<SinkError.Dropped>(error).error).throwable)
    }

    @Test
    fun `an interrupt that ends one sink's close does not reach the next sink's`() {
        val closing = CountDownLatch(1)
        val hangs = BatchRecorder(
            name = "hangs",
            onClose = {
                closing.countDown()
                try {
                    val _ = release.await(20, TimeUnit.SECONDS)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                }
            },
        )
        val _ = logger.addOrFail(hangs)
        val _ = logger.addOrFail(ChannelSink())

        (val closed = value, val took = duration) = closeInterruptedDuring(closing) { logger.close() }

        assertTrue(Thread.interrupted(), "the thread's interrupt was cleared")
        assertTrue(took < 5.seconds, "the close hung for $took")
        assertEquals(Ok(Unit), closed)
        assertEquals(listOf("footer"), file.readLines())
    }
}
