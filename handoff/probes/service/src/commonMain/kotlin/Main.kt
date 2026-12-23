import com.fromwau.kern.logger.*
import com.fromwau.kern.logger.file.Rolling
import com.fromwau.kern.path.Path
import com.fromwau.kern.process.*
import com.fromwau.kern.result.*
import kotlin.concurrent.atomics.*
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.*

/** Usage: MODE FILE threads perThread pauseEvery capacity (ls|wait:MS) (-|BYTES:KEEP) */
@OptIn(ExperimentalAtomicApi::class, DelicateCoroutinesApi::class, ExperimentalCoroutinesApi::class)
fun main(args: Array<String>) {
    val mode = args[0]
    if (mode == "bench") return bench(args[1])
    val threads = args[2].toInt()
    val perThread = args[3].toInt()
    val pauseEvery = args[4].toInt()
    val drop = if (args[6] == "ls") DropPolicy.LeastSevere else DropPolicy.Wait(args[6].substringAfter(":").toInt().milliseconds)
    val rolling = if (args[7] == "-") null else Rolling(args[7].substringBefore(":").toLong(), args[7].substringAfter(":").toInt())
    val service = ServiceLog(Log, Path(args[1]), args[5].toInt(), drop, rolling)
    service.install().onError { println("no logging: $it"); return }
    onCrash { e ->
        Log.tag("ingest").wtf(e) { "crashed" }
        service.shutdown()
    }
    val stopping = AtomicBoolean(false)
    val logged = AtomicLong(0)
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val pool = newFixedThreadPoolContext(threads, "worker")
    val slowest = AtomicLong(0)
    val inCalls = AtomicLong(0)
    val swaps = AtomicLong(0)
    val start = TimeSource.Monotonic.markNow()
    val work = scope.launch(pool, start = CoroutineStart.LAZY) {
        repeat(threads) { worker ->
            launch {
                val tagged = Log.tag(if (worker % 2 == 0) "ingest.parser" else "ingest.store")
                var spent = 0L
                var max = 0L
                var n = 0
                while (n < perThread && !stopping.load()) {
                    val log = tagged.forJob("job-$worker-$n", worker)
                    val t = TimeSource.Monotonic.markNow()
                    log.i("n" to n) { "handled a job of some ordinary length" }
                    val took = t.elapsedNow().inWholeNanoseconds
                    spent += took
                    if (took > max) max = took
                    log.d("n" to n) { "debug detail" }
                    n++
                    if (pauseEvery > 0 && n % pauseEvery == 0) delay(1.milliseconds)
                }
                val _ = logged.addAndFetch(n.toLong())
                val _ = inCalls.addAndFetch(spent)
                while (true) { val s = slowest.load(); if (max <= s || slowest.compareAndSet(s, max)) break }
            }
        }
    }
    onShutdownRequest(exitCode = 0) { request ->
        stopping.store(true)
        runBlocking { withTimeoutOrNull(3.seconds) { work.join() } }
        Log.tag("ingest").i("logged" to logged.load()) { "stopped by $request" }
        val t = TimeSource.Monotonic.markNow()
        service.shutdown()
        println("logged=${logged.load()} joined=${work.isCompleted} close=${t.elapsedNow()} slowestCallUs=${slowest.load() / 1000} swaps=${swaps.load()}")
    }.onError { Log.tag("ingest").e(it) { "no shutdown handling" } }
    if (mode == "debug") scope.launch {
        service.debugComponent("ingest.parser", 1.seconds).onError { println("no debug: $it") }
    }
    if (mode == "chaos") chaos(scope, service, stopping, swaps)
    work.start()
    if (mode == "crash") {
        runBlocking { delay(50.milliseconds) }
        throw IllegalStateException("boom")
    }
    runBlocking { work.join() }
    println("logged=${logged.load()} wall=${start.elapsedNow()} avgCallNs=${inCalls.load() / logged.load().coerceAtLeast(1)} slowestCallUs=${slowest.load() / 1000}")
    if (stopping.load()) return
    val t = TimeSource.Monotonic.markNow()
    service.shutdown()
    println("close=${t.elapsedNow()} health=${Log.sinks.value.map { it.name to it.health.value }}")
}

/** Everything at once: a sink that hangs under Wait, bad fields blocks, tags and sinks changed all the time. */
@OptIn(ExperimentalAtomicApi::class)
private fun chaos(scope: CoroutineScope, service: ServiceLog, stopping: AtomicBoolean, swaps: AtomicLong) {
    val hang = LogSink("hang", capacity = 100, drop = DropPolicy.Wait(200.milliseconds)) { _, _ ->
        runBlocking { delay(1000.seconds) }
        Ok(Unit)
    }
    Log.configure { it.copy(sinks = it.sinks + ConfiguredSink(hang, SinkConfig(LogLevel.OFF, tags = mapOf("bad" to LogLevel.INFO)))) }
        .onError { println("chaos: $it") }
    scope.launch {
        var on = false
        while (!stopping.load()) {
            on = !on
            Log.configure { config ->
                val sinks = config.sinks.filter { it.sink.name != "extra" }.map {
                    val tags = if (on) it.config.tags + ("ingest.parser" to LogLevel.DEBUG) else it.config.tags - "ingest.parser"
                    if (it.sink === service.file) it.copy(config = it.config.copy(tags = tags)) else it
                }
                config.copy(sinks = sinks + ConfiguredSink(LogSink("extra") { _, _ -> Ok(Unit) }))
            }.onError { println("chaos: $it") }
            val _ = swaps.addAndFetch(1)
            delay(2.milliseconds)
        }
    }
    val bad = Log.tag("bad")
    val throwing = bad.fields { error("no fields") }
    val hanging = bad.fields { runBlocking { delay(300.milliseconds) }; mapOf("slow" to true) }
    lateinit var chatty: TaggedLogger
    chatty = bad.fields { chatty.i { "from the block" }; mapOf("chatty" to true) }
    listOf(throwing, hanging, hanging, chatty).forEachIndexed { which, log ->
        scope.launch(Dispatchers.IO) {
            var n = 0
            while (!stopping.load()) { log.i("which" to which, "k" to n++) { "bad $which" }; delay(5.milliseconds) }
        }
    }
}
