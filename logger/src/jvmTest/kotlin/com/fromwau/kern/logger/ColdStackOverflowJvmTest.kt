package com.fromwau.kern.logger

import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.hostOs
import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.test.support.javaCommand
import java.io.File
import java.net.URL
import java.net.URLClassLoader
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.system.exitProcess
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicReference

/**
 * A program whose code has hardly run yet, so the logger's and the dispatcher's classes load on the full stack. It
 * overflows several times, logging the error at every level on the way out, and says after each what no longer works.
 */
internal object OverflowingProgram {
    private const val STACK = 250_000L

    private class Counting : LogSink {
        override val name = "counting"

        val last = AtomicReference("")

        override fun write(entry: LogEntry, config: SinkConfig): EmptyResult<SinkError> {
            last.set(entry.message)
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
            val last = sink.last.get()
            if (last != "after $round") end("silent after overflow $round: $flushed, last \"$last\"", code = 4)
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
    enum class First(
        val isConfiguredBefore: Boolean,
        val run: () -> Unit,
        val before: () -> Unit = {},
    ) {
        ENTRY(isConfiguredBefore = true, { Log.tag("app").e { "deep" } }),
        THROWING_MESSAGE(isConfiguredBefore = true, { Log.tag("app").e { throw IllegalStateException() } }),
        LOG(isConfiguredBefore = false, { Log.tag("app").e { "deep" } }),
        CONFIGURE(isConfiguredBefore = false, { Log.configure { it }.assertSuccess() }),
        LOG_AFTER_ANOTHER_LOGGER(isConfiguredBefore = false, { Log.tag("app").e { "deep" } }, ::useAnotherLogger),
        SINK(isConfiguredBefore = false, { val _ = StdoutSink() }),
        PLATFORM_SINK(isConfiguredBefore = false, { val _ = PlatformSink() }),
        LINE_RENDERER(isConfiguredBefore = false, { val _ = lineRenderer(ownFormat) }),
        TEXT_LINE(isConfiguredBefore = true, { val _ = LogFormat.TEXT.render(sample) }),
        JSON_LINE(isConfiguredBefore = true, { val _ = LogFormat.JSON.render(sample) }),
        CLOCK(isConfiguredBefore = false, { val _ = Clock.System.now() }),
    }

    private val sample =
        LogEntry(Clock.System.now(), "app", LogLevel.INFO, "sample", mapOf("count" to 1), IllegalStateException())

    private val ownFormat = LogFormat { it.message }

    private fun useAnotherLogger() {
        val own = Logger()
        own.tag("own").i { "own" }
        val _ = own.close()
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
        first.before()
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
            expect("a text line") { "sample" in LogFormat.TEXT.render(sample) }
            expect("a JSON line") { "sample" in LogFormat.JSON.render(sample) }
            expect("close") { Log.close().let { true } }
        }
        println(if (broken.isEmpty()) "fine" else "$broken")
        exitProcess(0)
    }
}

/** A program whose first use of the logger, or of what it is told, is on a thread with a small stack. */
internal object SmallStackProgram {
    enum class First(
        val threads: Int = 1,
        val mayOverflow: Boolean = false,
    ) {
        LOG,
        LOG_ON_SEVERAL_THREADS(threads = 8),
        LOG_WITHOUT_ROOM(threads = 8, mayOverflow = true),
        ENTRY,
        THROWING_MESSAGE,
    }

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
        val isLogFirst = first != First.ENTRY && first != First.THROWING_MESSAGE
        if (!isLogFirst) configure()
        if (first == First.THROWING_MESSAGE) Log.tag("app").e { "before" }
        val thrown = CopyOnWriteArrayList<Throwable>()
        val threads = List(first.threads) {
            Thread(
                null,
                {
                    try {
                        Log.tag("app").e { if (first == First.THROWING_MESSAGE) error("broken") else "small" }
                    } catch (e: Throwable) {
                        thrown += e
                    }
                },
                "small",
                args[1].toLong(),
            )
        }
        threads.forEach { it.start() }
        threads.forEach { it.join(20_000) }
        if (isLogFirst) {
            configure()
            Log.tag("app").e { "small" }
        }
        val flushed = Log.flush()
        val expected = if (first == First.THROWING_MESSAGE) "<message threw IllegalStateException>" else "small"
        val unexpected = if (first.mayOverflow) thrown.filter { it !is StackOverflowError } else thrown
        val isFine = unexpected.isEmpty() && threads.none { it.isAlive } && flushed == Ok(Flushed.FullyWritten) &&
            written.lastOrNull() == expected
        val at = unexpected.firstOrNull()?.stackTrace?.take(12)
        println(if (isFine) "fine" else "threw $unexpected at $at, $flushed, wrote $written")
        exitProcess(0)
    }
}

/**
 * A program in which one thread is still making the first logger when another, whose stack overflows, makes a sink. Its
 * class loader has the first thread wait for the second right before [HELD].
 */
internal object HalfMadeLoggerProgram {
    /** Loads after the making of a logger began and before its sink does. */
    private const val HELD = "com.fromwau.kern.logger.TaskFailures"

    private class Holding(urls: Array<URL>) : URLClassLoader(urls, getPlatformClassLoader()) {
        private val isHeld = AtomicBoolean(false)

        override fun findClass(name: String): Class<*> {
            if (name == HELD && isHeld.compareAndSet(false, true)) {
                val _ = loadClass(Inside::class.java.name).getMethod("overflow").invoke(null)
            }
            return super.findClass(name)
        }

        private companion object {
            init {
                // Otherwise the other thread waits for a lock this loader's first thread holds.
                val _ = registerAsParallelCapable()
            }
        }
    }

    @JvmStatic
    fun main(args: Array<String>) {
        val urls = System.getProperty("java.class.path").split(File.pathSeparator).map { File(it).toURI().toURL() }
        val _ = Holding(urls.toTypedArray()).loadClass(Inside::class.java.name).getMethod("run").invoke(null)
    }

    object Inside {
        private var isOver = false

        private fun recurse(): Int = try {
            recurse() + 1
        } catch (e: StackOverflowError) {
            try {
                val _ = PlatformSink()
            } catch (_: Throwable) {
            }
            throw e
        }

        @JvmStatic
        fun overflow() {
            val deep = Thread(
                null,
                {
                    try {
                        val _ = recurse()
                    } catch (_: StackOverflowError) {
                    }
                },
                "deep",
                250_000,
            )
            deep.start()
            deep.join(20_000)
            isOver = !deep.isAlive
        }

        @JvmStatic
        fun run() {
            val result = try {
                Log.tag("app").i { "after" }
                "over: $isOver, ${Log.flush()}"
            } catch (e: Throwable) {
                "over: $isOver, threw $e"
            }
            println(if (result == "over: true, ${Ok(Flushed.FullyWritten)}") "fine" else result)
            exitProcess(0)
        }
    }
}

/**
 * A program loaded by a class loader that loads one class at a time, whose lock a thread with a small stack holds while
 * it uses the logger first: whatever another thread loads for it has to wait for that lock.
 */
internal object LockedLoaderProgram {
    enum class Then { USE_LATER, RETURN }

    private class OneAtATime(urls: Array<URL>) : URLClassLoader(urls, getPlatformClassLoader())

    @JvmStatic
    fun main(args: Array<String>) {
        val urls = System.getProperty("java.class.path").split(File.pathSeparator).map { File(it).toURI().toURL() }
        val loader = OneAtATime(urls.toTypedArray())
        val method = if (args[0] == Then.USE_LATER.name) "run" else "holdForGood"
        val inside = loader.loadClass(Inside::class.java.name).getMethod(method, Any::class.java, String::class.java)
        val _ = inside.invoke(null, loader, args[1])
        if (method == "holdForGood") returnWhileLoading()
    }

    private fun returnWhileLoading() {
        var tries = 0
        while (Thread.getAllStackTraces().keys.none { it.name == "kern-logger-loading" } && tries < 400) {
            tries++
            Thread.sleep(10)
        }
        println(if (tries < 400) "fine" else "nothing was loading")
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

        @JvmStatic
        fun holdForGood(
            lock: Any,
            stack: String,
        ) {
            val holder = Thread(
                null,
                {
                    synchronized(lock) {
                        try {
                            Log.tag("app").i { "locked" }
                        } catch (_: StackOverflowError) {
                        }
                        Thread.sleep(Long.MAX_VALUE)
                    }
                },
                "holder",
                stack.toLong(),
            )
            holder.isDaemon = true
            holder.start()
        }
    }
}

/**
 * A program whose class loader takes its time for every class the logger's own threads load, as on a slow or busy
 * machine, while a thread with a small stack waits for them.
 */
internal object SlowLoaderProgram {
    /** What the logger allows a loading that stands still. */
    private const val LIMIT_MILLIS = 5_000

    private const val MILLIS_PER_CLASS = 12L

    /** How long the loading is slowed down in all: a sleep can take many times what it is asked for. */
    private const val SLOW_MILLIS = 9_000L

    /** Printed once the loading is well under way. */
    const val LOADING = "loading"

    private const val WELL_UNDER_WAY = 100

    private class Slow(urls: Array<URL>) : URLClassLoader(urls, getPlatformClassLoader()) {
        private val loaded = AtomicInteger(0)
        private val slowed = AtomicLong(0)

        override fun findClass(name: String): Class<*> {
            if (Thread.currentThread().name == "kern-logger-loading") {
                if (loaded.incrementAndGet() == WELL_UNDER_WAY) println(LOADING)
                if (slowed.get() < SLOW_MILLIS) slowDown()
            }
            return super.findClass(name)
        }

        private fun slowDown() {
            val start = System.nanoTime()
            Thread.sleep(MILLIS_PER_CLASS)
            // No more than a second, as the whole process may have stood still.
            val _ = slowed.addAndGet(((System.nanoTime() - start) / 1_000_000).coerceAtMost(1_000))
        }
    }

    @JvmStatic
    fun main(args: Array<String>) {
        val urls = System.getProperty("java.class.path").split(File.pathSeparator).map { File(it).toURI().toURL() }
        val inside = Slow(urls.toTypedArray()).loadClass(Inside::class.java.name)
        val _ = inside.getMethod("run", String::class.java).invoke(null, args[0])
    }

    object Inside {
        @JvmStatic
        fun run(stack: String) {
            var thrown: Throwable? = null
            val start = System.nanoTime()
            val small = Thread(
                null,
                {
                    try {
                        Log.tag("app").i { "small" }
                    } catch (e: Throwable) {
                        thrown = e
                    }
                },
                "small",
                stack.toLong(),
            )
            small.start()
            small.join(50_000)
            val millis = (System.nanoTime() - start) / 1_000_000
            val result = when {
                small.isAlive -> "hangs"
                thrown != null -> "threw $thrown after $millis ms"
                millis <= LIMIT_MILLIS -> "loaded in $millis ms, too fast to show anything"
                else -> "fine"
            }
            // The console sink writes the entry to the same stream.
            val _ = Log.flush()
            println(result)
            exitProcess(0)
        }
    }
}

/** A program that cannot start the watch over the loading, as where no further thread or memory is to be had. */
internal object WatchlessProgram {
    private class Refusing(urls: Array<URL>) : URLClassLoader(urls, getPlatformClassLoader()) {
        override fun findClass(name: String): Class<*> {
            if (name == "com.fromwau.kern.logger.StandstillWatch") {
                println("no watch")
                throw OutOfMemoryError("for a test")
            }
            return super.findClass(name)
        }
    }

    @JvmStatic
    fun main(args: Array<String>) {
        val urls = System.getProperty("java.class.path").split(File.pathSeparator).map { File(it).toURI().toURL() }
        val inside = Refusing(urls.toTypedArray()).loadClass(Inside::class.java.name)
        val _ = inside.getMethod("run", String::class.java).invoke(null, args[0])
    }

    object Inside {
        @JvmStatic
        fun run(stack: String) {
            var result = "hangs"
            val small = Thread(
                null,
                {
                    result = try {
                        Log.tag("app").i { "small" }
                        "fine"
                    } catch (e: Throwable) {
                        "threw $e"
                    }
                },
                "small",
                stack.toLong(),
            )
            small.start()
            small.join(20_000)
            val _ = Log.flush()
            println(result)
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
        val programs = SmallStackProgram.First.entries.filterNot { it.mayOverflow }.flatMap { first ->
            SMALL_STACKS.map { listOf(SmallStackProgram::class.java.name, first.name, "$it") }
        }
        assertEquals(programs.associateWith { "fine" }, lastLinesOf(programs))
    }

    @Test
    fun `a first use on a stack too small for it throws no more than an overflow and a later use works`() {
        val first = SmallStackProgram.First.LOG_WITHOUT_ROOM
        val program = listOf(SmallStackProgram::class.java.name, first.name, "$TINY_STACK")
        assertEquals(mapOf(program to "fine"), lastLinesOf(listOf(program)))
    }

    @Test
    fun `a first use that holds a lock the loading needs throws in time and a later use works`() {
        val program = lockedLoader(LockedLoaderProgram.Then.USE_LATER)
        assertEquals(mapOf(program to "fine"), lastLinesOf(listOf(program)))
    }

    @Test
    fun `a first use waits for a loading that is slow but goes on`() {
        val program = listOf(SlowLoaderProgram::class.java.name, "$SHORT_STACK")
        assertEquals(mapOf(program to "fine"), lastLinesOf(listOf(program)))
    }

    @Test
    fun `a first use waits for a loading that goes on after the whole process stood still`() {
        if (hostOs == HostOs.Windows) return println("skipped: Windows has no SIGSTOP")
        val output = File.createTempFile("kern-logger", ".txt")
        val command = javaCommand(SlowLoaderProgram::class, "$SHORT_STACK", jvmArgs = listOf("-Xmx256m"))
        val child = ProcessBuilder(command).redirectErrorStream(true).redirectOutput(output).start()
        try {
            val begun = TimeSource.Monotonic.markNow() + 30.seconds
            while (SlowLoaderProgram.LOADING !in output.readText() && begun.hasNotPassedNow()) Thread.sleep(10)
            child.signal("STOP")
            // Longer than a loading may stand still.
            Thread.sleep(7_000)
            child.signal("CONT")

            assertTrue(child.waitFor(60, TimeUnit.SECONDS), DID_NOT_END)
            val lines = output.readLines()
            assertContains(lines, SlowLoaderProgram.LOADING)
            assertEquals("fine", lines.last())
        } finally {
            val _ = child.destroyForcibly()
            val _ = output.delete()
        }
    }

    private fun Process.signal(name: String) {
        val kill = ProcessBuilder("kill", "-s", name, "${pid()}").inheritIO().start()
        check(kill.waitFor(10, TimeUnit.SECONDS) && kill.exitValue() == 0) { "kill -s $name failed" }
    }

    @Test
    fun `a first use on a small stack works though nothing can watch over the loading`() {
        val program = listOf(WatchlessProgram::class.java.name, "$SHORT_STACK")
        val output = outputsOf(listOf(program), heap = "256m", limit = 60.seconds)
            .single()
            ?.trimEnd()
            ?.lines()
            .orEmpty()
        assertContains(output, "no watch")
        assertEquals("fine", output.last())
    }

    @Test
    fun `a program ends while a thread still loads the logger`() {
        val program = lockedLoader(LockedLoaderProgram.Then.RETURN)
        assertEquals(mapOf(program to "fine"), lastLinesOf(listOf(program)))
    }

    @Test
    fun `an overflow while another thread makes the first logger breaks neither`() {
        val program = listOf(HalfMadeLoggerProgram::class.java.name)
        assertEquals(mapOf(program to "fine"), lastLinesOf(listOf(program)))
    }

    private fun lockedLoader(then: LockedLoaderProgram.Then) =
        listOf(LockedLoaderProgram::class.java.name, then.name, "$SHORT_STACK")

    /** Runs each of [programs], a main class and its arguments, in a JVM of its own, a few at a time. */
    private fun lastLinesOf(programs: List<List<String>>): Map<List<String>, String> =
        programs.chunked(PROCESSES).flatMap { some -> some.zip(lastLinesOfSome(some)) }.toMap()

    private fun lastLinesOfSome(programs: List<List<String>>): List<String> = outputsOf(
        programs,
        heap = "256m",
        limit = 60.seconds,
        withStandardError = false,
        // Standard error may get one at every level: whole ones are 600 MB, which take two cores 20 seconds.
        jvmArgs = listOf("-XX:MaxJavaStackTraceDepth=20"),
    ).map { output -> output?.trimEnd()?.lines()?.last() ?: DID_NOT_END }

    private companion object {
        const val PROCESSES = 4
        const val OVERFLOWS = 12
        val STACKS = listOf(250_000, 600_000)

        val SMALL_STACKS = listOf(SHORT_STACK, 180_000L, 300_000L)

        // Windows gives a thread 64 KB for it, less than the first use needs beside what the JVM keeps to itself.
        // Elsewhere the JVM raises it, and the first use works.
        const val TINY_STACK = 16_000
    }
}
