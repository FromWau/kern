package com.fromwau.kern.logger

import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.test.support.javaCommand
import com.fromwau.kern.test.support.runToEnd
import java.io.File
import java.io.FileDescriptor
import java.io.FileOutputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.system.exitProcess
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import java.util.concurrent.atomic.AtomicLong

private const val MADE = "the logger is made"
private const val DONE = "the logger is closed"

/** A program that makes a logger as its argument says, then uses all of it, and says what did not work. */
internal object LoggerLoadingProgram {
    private val written = AtomicInteger(0)

    private val isRefusing = AtomicBoolean(false)
    private val writeMillis = AtomicLong(0)

    private class Plain(
        override val name: String,
        override val onFailure: SinkFailure = SinkFailure.Drop(Duration.ZERO),
        override val capacity: Int = 100,
        override val drop: DropPolicy = DropPolicy.LeastSevere,
    ) : LogSink {
        override fun write(
            entry: LogEntry,
            config: SinkConfig,
        ): EmptyResult<SinkError> {
            val millis = writeMillis.get()
            if (millis > 0) Thread.sleep(millis)
            if (isRefusing.get()) return Err(SinkError.ClosedAlready)
            val _ = written.incrementAndGet()
            return Ok(Unit)
        }
    }

    private fun check(
        what: String,
        isTrue: Boolean,
    ) {
        if (!isTrue) print("$what did not work, ")
    }

    /** Prints [MADE] without what a println loads. */
    private fun sayMade() = FileOutputStream(FileDescriptor.out).write("$MADE\n".toByteArray())

    @JvmStatic
    fun main(args: Array<String>) {
        // Uses once what only this program needs, so that none of it is loaded after the mark.
        val plain = Plain("plain")
        val retrying = Plain("retrying", SinkFailure.Retry(10.milliseconds))
        val suspending = SuspendingSink("suspending", gather = Duration.ZERO) { entries, _ ->
            val _ = written.addAndGet(entries.size)
            Ok(Unit)
        }
        val full = listOf(DropPolicy.Newest, DropPolicy.Oldest, DropPolicy.LeastSevere, DropPolicy.Wait(1.milliseconds))
            .map { Plain("full $it", capacity = 1, drop = it) }
        val hanging = SuspendingSink("hanging", gather = Duration.ZERO, timeout = 20.milliseconds) { _, _ ->
            delay(5.seconds)
            Ok(Unit)
        }
        check("nothing", written.get() == 0 && Logger.Step.entries.isNotEmpty())
        Thread.sleep(1)
        runBlocking { delay(1.milliseconds) }

        val logger = if (args.single() == "Log") Log else Logger()
        sayMade()
        // As the JDK does with what nothing caught, on a heap that may be full.
        System.err.println("a line of the program's own")
        val log = logger.tag("app")
        log.i { "to the platform's sink" }
        val _ = logger.configure { LoggerConfig(listOf(plain, retrying, suspending).map(::ConfiguredSink)) }
        log.i("count" to 1, "none" to null) { "one" }
        log.e(IllegalStateException("for a test")) { "two" }
        log.e { error("for a test") }
        // The last logs an entry of the logger about it too.
        check("a flush", logger.flush(5.seconds) == Ok(Flushed.FullyWritten))
        check("a write", written.get() == 12)
        isRefusing.set(true)
        log.i { "refused" }
        val _ = logger.flush(5.seconds)
        isRefusing.set(false)
        val _ = logger.flush(5.seconds)
        logger.mend()
        // As a full heap does, which is what fails a worker.
        val isDue = AtomicBoolean(true)
        logger.failAt = { step ->
            if (step == Logger.Step.TAKEN && isDue.compareAndSet(true, false)) throw IllegalStateException("for a test")
        }
        log.i { "lost with its worker" }
        val _ = logger.flush(5.seconds)
        isDue.set(true)
        logger.failAt = { step ->
            if (step == Logger.Step.RESUMING && isDue.compareAndSet(true, false)) error("for a test")
        }
        log.i { "lost with its send" }
        val _ = logger.flush(5.seconds)
        logger.failAt = null
        check("a worker that fails", !isDue.get())
        val _ = logger.configure { config -> config.copy(sinks = config.sinks.drop(1)) }
        val _ = runBlocking { logger.awaitFlushed(5.seconds) }
        val _ = logger.close(5.seconds)
        writeMillis.set(30)
        val _ = logger.configure { LoggerConfig((full + hanging).map(::ConfiguredSink)) }
        repeat(5) { log.i { "too many" } }
        val _ = logger.flush(1.milliseconds)
        val _ = logger.flush(5.seconds)
        repeat(5) { log.i { "too many" } }
        val _ = logger.close(1.milliseconds)
        writeMillis.set(0)
        logger.holdUntilConfigured()
        log.fields { "held" to true }.i { "held" }
        log.fields("job" to 7).i { "held" }
        log.fields { error("for a test") }.i { "held" }
        // One more than fits.
        repeat(1_024) { log.v { "held" } }
        val quiet = SinkConfig(level = LogLevel.WARN, tags = mapOf("app" to LogLevel.INFO))
        val _ = logger.configure { LoggerConfig(listOf(ConfiguredSink(plain, quiet) { error("for a test") })) }
        val _ = logger.flush(5.seconds)
        val _ = logger.configure { LoggerConfig(emptyList()) }
        while (logger.draining.value.isNotEmpty()) Thread.sleep(1)
        println(DONE)
        println("ended")
        exitProcess(0)
    }
}

class LoggerLoadingJvmTest {
    private fun classFiles(): List<File> = File(Logger::class.java.protectionDomain.codeSource.location.toURI())
        .resolve("com/fromwau/kern/logger")
        .listFiles { file -> file.extension == "class" }
        .orEmpty()
        .toList()

    @Test
    fun `a logger once made loads nothing a full heap could break to log flush fail remove a sink or close`() {
        // A class with an initializer, or one made for an invokedynamic call: a full heap can break both for good.
        val breakable = Regex("""Initializing '([^']+)' \(0x|^(\S*\$\$\S*) source:""", RegexOption.MULTILINE)
        val logged = listOf("-Xlog:class+init=info:stdout:none", "-Xlog:class+load=info:stdout:none")
        // On Linux, finding out about colours reads a file, which hides what is not loaded elsewhere.
        val runs = listOf("Log" to logged, "Logger" to logged, "Log" to logged + "-Dos.name=Mac OS X")
        for ((val kind = first, val jvmArgs = second) in runs) {
            val output = runToEnd(javaCommand(LoggerLoadingProgram::class, kind, jvmArgs = jvmArgs)).output

            assertContains(output, "ended")
            // Asked for where an offer has failed for want of memory, which would fail again to load it.
            assertContains(output.substringBefore(MADE), "${Offered.Waiting::class.java.name} source:")
            assertFalse("did not work" in output, output.lines().firstOrNull { "did not work" in it })
            // Sure to be loaded late, or this found nothing because the JVM words it another way.
            assertContains(output.substringAfter(DONE), Regex("""Initializing 'java/lang/Shutdown' \(0x"""))
            val late = breakable
                .findAll(output.substringAfter(MADE).substringBefore(DONE))
                .map { it.groupValues[1] + it.groupValues[2] }
            // The first are the program's own. The JDK makes the others of a method handle it called often enough, and
            // does without where that fails.
            val ignored = listOf("com/fromwau/kern/logger/LoggerLoadingProgram", "java/lang/invoke/LambdaForm")
            val broken = late.filterNot { name -> ignored.any(name::startsWith) }.toList()
            // What the JVM logged up to the first of them tells what loads it.
            val upToFirst = broken.firstOrNull()?.let { name ->
                val lines = output.substringAfter(MADE).lines()
                lines.take(lines.indexOfFirst { name in it } + 1).takeLast(12)
            }
            assertEquals(emptyList(), broken, "$kind, ${jvmArgs.last()}: $upToFirst")
        }
    }

    @Test
    fun `every kind of report is loaded once a logger is made`() {
        val logged = listOf("-Xlog:class+load=info:stdout:none")
        val output = runToEnd(javaCommand(LoggerLoadingProgram::class, "Logger", jvmArgs = logged)).output
        val early = output.substringBefore(MADE)

        val kinds = classFiles().map { it.nameWithoutExtension }.filter { it.startsWith("LoggerReport$") }
        val late = kinds.filterNot { "com.fromwau.kern.logger.$it source:" in early }

        assertContains(kinds, "LoggerReport\$SinkFailed")
        assertEquals(emptyList(), late)
    }

    @Test
    fun `every initializer of the logger has run once a logger is made`() {
        val logged = listOf("-Xlog:class+init=info:stdout:none")
        val output = runToEnd(javaCommand(LoggerLoadingProgram::class, "Logger", jvmArgs = logged)).output
        val early = Regex("""Initializing 'com/fromwau/kern/logger/([^']+)' \(0x""")
            .findAll(output.substringBefore(MADE))
            .map { it.groupValues[1] }
            .toSet()

        // A class file names its initializer if it has one. To ask the class itself would run it.
        val late = classFiles()
            .filter { "<clinit>" in it.readText(Charsets.ISO_8859_1) }
            .map { it.nameWithoutExtension } - early

        assertContains(early, "LoggerKt")
        assertEquals(emptyList(), late)
    }
}
