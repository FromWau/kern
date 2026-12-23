package com.fromwau.kern.logger

import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertSuccess
import java.io.File
import java.net.URL
import java.net.URLClassLoader
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * A program whose code has hardly run yet, so the logger's and the dispatcher's classes load on the full stack. It
 * overflows several times, logging the error at every level on the way out, and says after each what no longer works.
 */
internal object OverflowingProgram {
    private const val STACK = 250_000L

    private class Counting : LogSink {
        override val name = "counting"

        @Volatile
        var last = ""

        override fun write(entry: LogEntry, config: SinkConfig): EmptyResult<SinkError> {
            last = entry.message
            return Ok(Unit)
        }
    }

    private val log = Log.tag("app")

    private fun recurse(depth: Int): Int = try {
        recurse(depth + 1) + 1
    } catch (e: StackOverflowError) {
        log.e(e) { "overflowed at $depth" }
        throw e
    }

    private fun overflow() {
        val deep = Thread(
            null,
            {
                try {
                    val _ = recurse(0)
                } catch (_: StackOverflowError) {
                }
            },
            "deep",
            STACK,
        )
        deep.start()
        deep.join(20_000)
        if (deep.isAlive) end("the overflowing thread hangs", code = 3)
    }

    private fun end(message: String, code: Int): Nothing {
        println(message)
        exitProcess(code)
    }

    @JvmStatic
    fun main(args: Array<String>) {
        val sink = Counting()
        Log.configure { LoggerConfig(listOf(ConfiguredSink(sink))) }.assertSuccess()
        // A template too, as the JVM can link none any more once its first one failed on a full stack.
        repeat(3) { log.i { "call $it" } }
        repeat(args.single().toInt()) { round ->
            overflow()
            log.e { "after $round" }
            val flushed = Log.flush(5.seconds)
            if (sink.last != "after $round") end("silent after overflow $round: $flushed, last \"${sink.last}\"", code = 4)
            val ran = CountDownLatch(1)
            val _ = CoroutineScope(Dispatchers.IO).launch { ran.countDown() }
            if (!ran.await(5, TimeUnit.SECONDS)) end("Dispatchers.IO is dead after overflow $round", code = 5)
        }
        end("fine", code = 0)
    }
}

/**
 * A program that overflows once, running the [First] thing it is told at every level on the way out, before anything
 * else used the logger or, for some, `kotlin.time`. It then prints what no longer works.
 */
internal object FirstUseProgram {
    enum class First(val isConfiguredBefore: Boolean, val run: () -> Unit) {
        ENTRY(isConfiguredBefore = true, { Log.tag("app").e { "deep" } }),
        THROWING_MESSAGE(isConfiguredBefore = true, { Log.tag("app").e { throw IllegalStateException() } }),
        LOG(isConfiguredBefore = false, { Log.tag("app").e { "deep" } }),
        CONFIGURE(isConfiguredBefore = false, { Log.configure { it }.assertSuccess() }),
        CLOCK(isConfiguredBefore = false, { val _ = Clock.System.now() }),
    }

    private val written = CopyOnWriteArrayList<String>()

    private fun configure() {
        val sink = LogSink("kept") { entry, _ ->
            written += entry.message
            Ok(Unit)
        }
        Log.configure { LoggerConfig(listOf(ConfiguredSink(sink))) }.assertSuccess()
    }

    private fun recurse(first: First): Int = try {
        recurse(first) + 1
    } catch (e: StackOverflowError) {
        try {
            first.run()
        } catch (_: Throwable) {
        }
        throw e
    }

    @JvmStatic
    fun main(args: Array<String>) {
        val first = First.valueOf(args[0])
        if (first.isConfiguredBefore) configure()
        val deep = Thread(
            null,
            {
                try {
                    val _ = recurse(first)
                } catch (_: StackOverflowError) {
                }
            },
            "deep",
            args[1].toLong(),
        )
        deep.start()
        deep.join(20_000)
        val broken = buildList {
            fun expect(what: String, works: () -> Boolean) {
                try {
                    if (!works()) add(what)
                } catch (e: Throwable) {
                    add("$what threw $e")
                }
            }
            expect("the overflowing thread") { !deep.isAlive }
            if (!first.isConfiguredBefore) expect("configure") { configure().let { true } }
            expect("the first flush") { Log.flush().let { true } }
            expect("a log call") { Log.tag("app").e { "after" }.let { true } }
            expect("a throwing message") { Log.tag("app").e { error("broken") }.let { true } }
            expect("flush") { Log.flush() == Ok(Flushed.FullyWritten) }
            expect("health") { Log.sinks.value.single().health.value.failures == 0L }
            expect("the entries: ${written.takeLast(3)}") {
                written.takeLast(3).first() == "after" && written.last() == "<message threw IllegalStateException>"
            }
            expect("close") { Log.close().let { true } }
        }
        println(if (broken.isEmpty()) "fine" else "$broken")
        exitProcess(0)
    }
}

/** A program whose first use of the logger, or of what it is told, is on a thread with a small stack. */
internal object SmallStackProgram {
    enum class First { LOG, ENTRY, THROWING_MESSAGE }

    @JvmStatic
    fun main(args: Array<String>) {
        val first = First.valueOf(args[0])
        val written = CopyOnWriteArrayList<String>()
        fun configure() {
            val sink = LogSink("kept") { entry, _ ->
                written += entry.message
                Ok(Unit)
            }
            Log.configure { LoggerConfig(listOf(ConfiguredSink(sink))) }.assertSuccess()
        }
        if (first != First.LOG) configure()
        if (first == First.THROWING_MESSAGE) Log.tag("app").e { "before" }
        var thrown: Throwable? = null
        val small = Thread(
            null,
            {
                try {
                    Log.tag("app").e { if (first == First.THROWING_MESSAGE) error("broken") else "small" }
                } catch (e: Throwable) {
                    thrown = e
                }
            },
            "small",
            args[1].toLong(),
        )
        small.start()
        small.join(20_000)
        if (first == First.LOG) {
            configure()
            Log.tag("app").e { "small" }
        }
        val flushed = Log.flush()
        val expected = if (first == First.THROWING_MESSAGE) "<message threw IllegalStateException>" else "small"
        val isFine = thrown == null && flushed == Ok(Flushed.FullyWritten) && written.lastOrNull() == expected
        println(if (isFine) "fine" else "threw $thrown, $flushed, wrote $written")
        exitProcess(0)
    }
}

/**
 * A program loaded by a class loader that loads one class at a time, whose lock a thread with a small stack holds while
 * it uses the logger first: whatever another thread loads for it has to wait for that lock.
 */
internal object LockedLoaderProgram {
    private class OneAtATime(urls: Array<URL>) : URLClassLoader(urls, getPlatformClassLoader())

    @JvmStatic
    fun main(args: Array<String>) {
        val urls = System.getProperty("java.class.path").split(File.pathSeparator).map { File(it).toURI().toURL() }
        val loader = OneAtATime(urls.toTypedArray())
        val run = loader.loadClass(Inside::class.java.name).getMethod("run", Any::class.java, String::class.java)
        val _ = run.invoke(null, loader, args[0])
    }

    object Inside {
        @JvmStatic
        fun run(
            lock: Any,
            stack: String,
        ) {
            var thrown: Throwable? = null
            val holder = Thread(
                null,
                {
                    synchronized(lock) {
                        repeat(3) {
                            try {
                                Log.tag("app").i { "locked" }
                            } catch (e: Throwable) {
                                thrown = e
                            }
                        }
                    }
                },
                "holder",
                stack.toLong(),
            )
            holder.start()
            holder.join(20_000)
            if (holder.isAlive) {
                println("hangs")
                Runtime.getRuntime().halt(1)
            }
            Log.tag("app").i { "free" }
            val flushed = Log.flush()
            val isFine = thrown is StackOverflowError && flushed == Ok(Flushed.FullyWritten)
            println(if (isFine) "fine" else "threw $thrown, then $flushed")
            exitProcess(0)
        }
    }
}

class ColdStackOverflowJvmTest {
    @Test
    fun `a program that logs an overflow at every level keeps its sinks and its dispatcher`() {
        val programs = List(PROCESSES) { listOf(OverflowingProgram::class.java.name, "$OVERFLOWS") }
        assertEquals(programs.associateWith { "fine" }, lastLinesOf(programs))
    }

    @Test
    fun `a logger first used on a full stack works from then on`() {
        val programs = FirstUseProgram.First.entries.flatMap { first ->
            STACKS.map { listOf(FirstUseProgram::class.java.name, first.name, "$it") }
        }
        assertEquals(programs.associateWith { "fine" }, lastLinesOf(programs))
    }

    @Test
    fun `a thread with a small stack can be the first to use a logger`() {
        val programs = SmallStackProgram.First.entries.flatMap { first ->
            SMALL_STACKS.map { listOf(SmallStackProgram::class.java.name, first.name, "$it") }
        }
        assertEquals(programs.associateWith { "fine" }, lastLinesOf(programs))
    }

    @Test
    fun `a first use that holds a lock the loading needs throws in time and a later use works`() {
        val program = listOf(LockedLoaderProgram::class.java.name, "${SMALL_STACKS.first()}")
        assertEquals(mapOf(program to "fine"), lastLinesOf(listOf(program)))
    }

    /** Runs each of [programs], a main class and its arguments, in a JVM of its own, a few at a time. */
    private fun lastLinesOf(programs: List<List<String>>): Map<List<String>, String> =
        programs.chunked(PROCESSES).flatMap { some -> some.zip(lastLinesOfSome(some)) }.toMap()

    private fun lastLinesOfSome(programs: List<List<String>>): List<String> {
        val children = programs.map { program ->
            val output = File.createTempFile("kern-logger", ".txt")
            val command = listOf(
                File(System.getProperty("java.home"), "bin/java").path,
                "-Xmx256m",
                "-cp",
                System.getProperty("java.class.path"),
            )
            // Standard error may get a stack trace at every level, millions of lines.
            val child = ProcessBuilder(command + program)
                .redirectError(ProcessBuilder.Redirect.DISCARD)
                .redirectOutput(output)
                .start()
            child to output
        }
        return try {
            children.map { (val child = first, val output = second) ->
                if (child.waitFor(60, TimeUnit.SECONDS)) {
                    output.useLines { it.lastOrNull() } ?: "nothing, exit ${child.exitValue()}"
                } else {
                    "the program did not end"
                }
            }
        } finally {
            children.forEach { (val child = first, val output = second) ->
                val _ = child.destroyForcibly()
                val _ = output.delete()
            }
        }
    }

    private companion object {
        const val PROCESSES = 4
        const val OVERFLOWS = 12
        val STACKS = listOf(250_000, 600_000)

        // The JVM raises the first to the smallest it has.
        val SMALL_STACKS = listOf(16_000, 180_000, 300_000)
    }
}
