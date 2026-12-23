@file:OptIn(ExperimentalAtomicApi::class)
package trials

import com.fromwau.kern.logger.*
import com.fromwau.kern.logger.file.FileSink
import com.fromwau.kern.logger.file.Rolling
import com.fromwau.kern.path.Path
import com.fromwau.kern.process.exit
import com.fromwau.kern.result.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlin.concurrent.atomics.*
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

expect fun atExit(block: () -> Unit)
expect fun exitNow(code: Int): Nothing
expect fun threads(n: Int, block: (Int) -> Unit)

private fun file(path: String, rolling: Rolling? = null) = ConfiguredSink(
    FileSink(Path(path), name = "file", drop = DropPolicy.Wait(10.seconds), rolling = rolling),
    SinkConfig(LogLevel.VERBOSE),
)

/** Small programs, each one question: trial NAME ARGS... */
fun trial(args: List<String>) {
    val log = Log.tag("trial")
    when (args[0]) {
        // a terminal nobody reads: does the process end after close?
        "stuck" -> {
            Log.configure { LoggerConfig(listOf(ConfiguredSink(StderrSink()))) }.assertOk()
            repeat(5000) { log.i { "line $it of a long, long, long, long, long, long, long, long, long text" } }
            val t = TimeSource.Monotonic.markNow()
            val closed = Log.close(300.milliseconds)
            println("close took ${t.elapsedNow().inWholeMilliseconds} ms: $closed")
            when (args[1]) {
                "return" -> return
                "exitProcess" -> kotlin.system.exitProcess(3)
                "exit" -> exit(3)
            }
        }
        // a sink of one's own that never returns: does the process end?
        "hang" -> {
            Log.configure { LoggerConfig(listOf(ConfiguredSink(LogSink("h") { _, _ -> while (true) runBlocking { delay(1000) }; Ok(Unit) }))) }.assertOk()
            log.i { "x" }
            println(Log.close(300.milliseconds))
        }
        "unconfigured" -> { log.i { "an unconfigured library's line" }; Log.close().assertOk() }
        "noclose" -> repeat(2000) { log.i { "line $it" } }
        "hook" -> {
            Log.configure { LoggerConfig(listOf(file(args[1]))) }.assertOk()
            atExit { log.i { "from the hook, after close" }; if (args[2] == "close") println(Log.close()) }
            log.i { "main" }
            println(Log.close())
        }
        "flood" -> {
            Log.configure { LoggerConfig(listOf(file(args[1]))) }.assertOk()
            val logged = AtomicLong(0)
            threads(16) { t -> var i = 0; while (true) { log.v { "t$t i${i++}" }; logged.incrementAndFetch() } }
            runBlocking { delay(200) }
            val before = logged.load()
            val t = TimeSource.Monotonic.markNow()
            val closed = Log.close()
            println("before close $before, after ${logged.load()}, took ${t.elapsedNow().inWholeMilliseconds} ms $closed")
        }
        "two" -> {
            val rolling = args.getOrNull(3)?.toLong()?.let { Rolling(maxBytes = it, keep = 1000) }
            Log.configure { LoggerConfig(listOf(file(args[1], rolling))) }.assertOk()
            repeat(50_000) { log.i { "${args[2]} $it padding padding padding" } }
            println(Log.close())
        }
        "throws" -> {
            Log.configure { LoggerConfig(listOf(ConfiguredSink(StderrSink(format = sift.personFormat(false))), file(args[1]))) }.assertOk()
            log.i { error("bad block\nsecond") }
            log.i { error("bad block again") }
            log.e(IllegalStateException("kept")) { throw NotImplementedError() }
            fun deep(): String = deep() + "x"
            if (args[2] == "deep") log.i { deep() }
            log.i { "goes on" }
            println(Log.close())
        }
        "chars" -> {
            Log.configure { LoggerConfig(listOf(ConfiguredSink(StderrSink()), file(args[1]))) }.assertOk()
            log.i("f" to "x\u202Ey") { "c1 \u009b31m nel \u0085 ls \u2028 bidi \u202E end cr \r over bs \b del \u007f back\\slash" }
            log.i { "fake\n2026-01-01T00:00:00.000+01:00 ERROR   root - posing" }
            println(Log.close())
        }
        // 8 threads, 100,000 lines, every default: what is left?
        "burst" -> {
            val sink = if (args[1] == "file") FileSink(Path(args[2])) else StderrSink()
            Log.configure { LoggerConfig(listOf(ConfiguredSink(sink))) }.assertOk()
            val left = AtomicInt(8)
            threads(8) { t -> repeat(12_500) { i -> log.i { "t$t i$i" } }; left.decrementAndFetch() }
            while (left.load() > 0) runBlocking { delay(1) }
            println(Log.close())
        }
        // no logger: is it kern:terminal alone?
        "termstuck" -> {
            threads(1) { val e = com.fromwau.kern.terminal.defaultTerminal(); while (true) e.err("x".repeat(100) + "\n") }
            runBlocking { delay(500) }
            println("main ends")
        }
        "cost" -> {
            val n = 20_000_000
            Log.configure { LoggerConfig(emptyList()) }.assertOk()
            var built = 0
            repeat(3) {
                val t = TimeSource.Monotonic.markNow()
                repeat(n) { i -> log.d("a" to i) { built++; "m $i" } }
                val a = t.elapsedNow()
                repeat(n) { i -> log.d { built++; "m $i" } }
                val b = t.elapsedNow() - a
                println("no sinks: with field ${a.inWholeNanoseconds.toDouble() / n} ns, message only ${b.inWholeNanoseconds.toDouble() / n} ns, built $built")
            }
        }
    }
}

private fun <T> Result<T, *>.assertOk() { onError { error("$it") } }

fun hello(how: String) {
    val terminal = com.fromwau.kern.terminal.defaultTerminal()
    if (how == "println") {
        terminal.err("hello\n")
        exit(0)
    }
    val sinks = listOfNotNull(
        ConfiguredSink(StderrSink(format = sift.personFormat(false))),
        if (how == "file") file("tmp/hello.log") else null,
    )
    Log.configure { LoggerConfig(sinks) }.assertOk()
    Log.tag("t").i { "hello" }
    Log.close().assertOk()
    exit(0)
}
