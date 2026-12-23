import com.fromwau.kern.logger.*
import com.fromwau.kern.logger.file.FileSink
import com.fromwau.kern.logger.test.*
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.*
import kotlin.random.Random
import kotlin.test.*
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime
import kotlinx.coroutines.*

class LoggingTest {
    private val sink = TestSink()
    private val logger = Logger()

    private fun configure(vararg sinks: LogSink, level: LogLevel = LogLevel.VERBOSE) =
        logger.configure { LoggerConfig(sinks.map { ConfiguredSink(it, SinkConfig(level)) }) }.assertSuccess()

    private fun out(name: String) = Path("t/out/test-${Random.nextInt(1_000_000)}-$name.log")

    @Test
    fun jobFieldsAreOnEveryLine() = runBlocking {
        configure(sink)
        val log = logger.tag("parser").forJob("j1", 3)
        log.i("n" to 1) { "a" }
        log.e(IllegalStateException("x")) { "b" }
        repeat(2) {
            val entry = sink.awaitEntry()
            assertEquals("j1", entry.fields["job"])
            assertEquals(3, entry.fields["worker"])
        }
        logger.close().assertSuccess()
    }

    @Test
    fun aCallersFieldSilentlyReplacesTheJobId() = runBlocking {
        configure(sink)
        logger.tag("parser").forJob("j1", 3).i("job" to "other") { "a" }
        println("PROBE dupkey ${sink.awaitEntry().fields}")
    }

    @Test
    fun throwingMessage() = runBlocking {
        configure(sink)
        logger.tag("t").i { error("bad") }
        logger.tag("t").i { throw AssertionError("an Error") }
        logger.tag("t").i { throw CancellationException("cancelled") }
        logger.awaitFlushed()
        sink.received.forEach { println("PROBE throwing ${it.tag} ${it.level} ${it.message.take(120)} ${it.throwable?.let { t -> t::class.simpleName }}") }
        println("PROBE throwing close ${logger.close()}")
    }

    @Test
    fun hugeAndNastyMessages() = runBlocking {
        val json = FileSink(out("json"), format = LogFormat.JSON)
        val text = FileSink(out("text"))
        configure(json, text)
        val log = logger.tag("t")
        log.i { "x".repeat(30_000_000) }
        log.i("a b" to "v 1=2", "nl" to "x\ny", "q" to "\"") { "line\n2026-12-22T00:00:00.000+01:00 ERROR   forged - fake" }
        log.i { "nul\u0000 esc\u001b[31m lone\ud800 end" }
        val loop = IllegalStateException("one")
        loop.addSuppressed(IllegalArgumentException("two", loop))
        log.e(loop) { "cyclic" }
        println("PROBE huge ${logger.close(30.seconds)} ${json.path} ${text.path}")
    }

    @Test
    fun loggingFromInsideASink() = runBlocking {
        val chatty = LogSink("chatty") { entry, _ ->
            logger.tag("inner").i { "saw ${entry.message}" }
            logger.close(1.seconds).let { println("PROBE close inside a sink: $it") }
            Ok(Unit)
        }
        configure(chatty, sink)
        logger.tag("t").i { "hello" }
        delay(300.milliseconds)
        println("PROBE inside ${sink.received.map { it.message }} ${logger.close()}")
    }

    @Test
    fun twoChattySinksPingPong() = runBlocking {
        var calls = 0
        fun chatty(name: String) = LogSink(name) { entry, _ ->
            calls++
            logger.tag("inner").i { "$name saw ${entry.message.take(20)}" }
            Ok(Unit)
        }
        configure(chatty("a"), chatty("b"))
        logger.tag("t").i { "hello" }
        delay(300.milliseconds)
        configure()
        println("PROBE pingpong calls=$calls from one line")
    }

    @Test
    fun configureUnderLoad() = runBlocking {
        val path = out("reload")
        fun file() = FileSink(path, format = LogFormat.JSON, capacity = 200_000)
        configure(file())
        val writers = List(8) { w ->
            launch(Dispatchers.Default) { repeat(5000) { n -> logger.tag("t").i("w" to w, "n" to n) { "m" } } }
        }
        var swaps = 0
        while (writers.any { it.isActive }) { configure(file()); swaps++; delay(1.milliseconds) }
        println("PROBE reload swaps=$swaps ${logger.close()} $path")
    }

    @Test
    fun afterClose() = runBlocking {
        val path = out("after")
        val file = FileSink(path)
        configure(file)
        logger.tag("t").i { "before" }
        println("PROBE close1 ${logger.close()}")
        logger.tag("t").i { "after" }
        println("PROBE close2 ${logger.close()} $path ${logger.sinks.value.single().state.value}")
    }

    @Test
    fun aHangingSinkBoundsClose() = runBlocking {
        val hang = LogSink("hang") { _, _ -> runBlocking { delay(4.seconds) }; Ok(Unit) }
        configure(hang, sink)
        logger.tag("t").i { "a" }
        val result: Any
        val took = measureTime { result = logger.close(500.milliseconds) }
        println("PROBE hang took=$took $result other=${sink.received.size}")
    }

    @Test
    fun mutableFieldIsReadLate() = runBlocking {
        val path = out("mutable")
        val slow = LogSink("slow") { _, _ -> Ok(Unit) }
        configure(FileSink(path, format = LogFormat.JSON), slow)
        val list = mutableListOf<Int>()
        repeat(2000) { list.add(it % 10); if (list.size > 5) list.clear(); logger.tag("t").i("size" to list.size, "list" to list, "safe" to list.toList()) { "x" } }
        println("PROBE mutable ${logger.close()} $path")
    }

    @Test
    fun unwritableAtSetup() = runBlocking {
        val configured = logger.configure { LoggerConfig(listOf(ConfiguredSink(FileSink(Path("/proc/nope/a.log"))))) }
        logger.tag("t").i { "a" }
        val took = measureTime { println("PROBE unwritable configure=$configured close=${logger.close()}") }
        println("PROBE unwritable took $took")
    }

    @Test
    fun healthOfDropsWithoutFailure() = runBlocking {
        val slow = LogSink("slow", capacity = 10) { _, _ -> runBlocking { delay(1.milliseconds) }; Ok(Unit) }
        configure(slow)
        repeat(1000) { logger.tag("t").i { "$it" } }
        println("PROBE drops ${logger.sinks.value.single().health.value} ${logger.flush()} ${logger.close()}")
    }

    @Test
    fun levelsPerTag() = runBlocking {
        logger.configure { LoggerConfig(listOf(ConfiguredSink(sink, SinkConfig(LogLevel.INFO, tags = mapOf("net" to LogLevel.DEBUG, "net.http" to LogLevel.OFF))))) }.assertSuccess()
        val tags = listOf("net", "net.dns", "net.http", "net.http.x", "network", "net.", "", ".", "NET")
        println("PROBE takesDebug ${tags.map { it to logger.tag(it).takes(LogLevel.DEBUG) }} takesOff=${logger.tag("net").takes(LogLevel.OFF)}")
        println("PROBE badtag ${logger.configure { c -> c.copy(sinks = c.sinks.map { it.copy(config = it.config.copy(tags = mapOf("a..b" to LogLevel.DEBUG))) }) }}")
        println("PROBE typotag ${logger.configure { c -> c.copy(sinks = c.sinks.map { it.copy(config = it.config.copy(tags = mapOf("nte" to LogLevel.DEBUG))) }) }}")
    }

    @Test
    fun badFieldsBlocks() = runBlocking {
        configure(sink)
        var runs = 0
        logger.tag("t").fields { runs++; error("no") }.i("own" to 1) { "a" }
        logger.tag("t").fields { throw CancellationException("c") }.i("own" to 1) { "b" }
        lateinit var self: TaggedLogger
        self = logger.tag("t").fields { self.i { "inner" }; mapOf("x" to 1) }
        self.i { "outer" }
        val hang = logger.tag("t").fields { runBlocking { delay(3.seconds) }; mapOf("slow" to 1) }
        val first = launch(Dispatchers.Default) { println("PROBE hang own call ${measureTime { hang.i { "h0" } }}") }
        delay(100.milliseconds)
        repeat(3) { println("PROBE hang other call ${measureTime { hang.i { "h${it + 1}" } }}") }
        delay(1.seconds)
        repeat(2) { println("PROBE hang other call later ${measureTime { hang.i { "h" } }}") }
        first.join()
        logger.awaitFlushed().let { println("PROBE fields flush $it") }
        sink.received.forEach { println("PROBE fields ${it.tag} ${it.message.take(90)} ${it.fields}") }
        println("PROBE fields runs=$runs ${logger.close()}")
    }

    @Test
    fun waitWithAHangingSink() = runBlocking {
        val hang = LogSink("hang", capacity = 5, drop = DropPolicy.Wait(300.milliseconds)) { _, _ -> runBlocking { delay(3.seconds) }; Ok(Unit) }
        configure(hang, sink)
        val log = logger.tag("t")
        println("PROBE wait calls ${List(12) { measureTime { log.i { "$it" } }.inWholeMilliseconds }}")
        val took = measureTime { println("PROBE wait close ${logger.close(500.milliseconds)}") }
        println("PROBE wait close took $took other=${sink.received.size}")
    }

    @Test
    fun rollingFromTwoSinksUnderLoad() = runBlocking {
        val path = out("roll")
        val other = Logger()
        fun sink() = FileSink(path, format = LogFormat.JSON, drop = DropPolicy.Wait(5.seconds), rolling = com.fromwau.kern.logger.file.Rolling(100_000, 60))
        configure(sink())
        other.configure { LoggerConfig(listOf(ConfiguredSink(sink()))) }.assertSuccess()
        List(8) { w ->
            launch(Dispatchers.Default) { repeat(3000) { n -> (if (w % 2 == 0) logger else other).tag("t").i("job" to "$w-$n", "worker" to w, "n" to n) { "m" } } }
        }.joinAll()
        println("PROBE roll2 ${logger.close()} ${other.close()} $path")
    }
}
