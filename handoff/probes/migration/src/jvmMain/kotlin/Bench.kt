import ch.qos.logback.classic.AsyncAppender
import ch.qos.logback.classic.LoggerContext
import ch.qos.logback.classic.encoder.PatternLayoutEncoder
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.FileAppender
import com.fromwau.kern.logger.*
import com.fromwau.kern.logger.file.FileSink
import com.fromwau.kern.path.Path as KPath
import com.fromwau.kern.result.*
import java.io.File
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread
import kotlin.time.Duration.Companion.seconds

class Subject(val enabled: (Int) -> Unit, val disabled: (Int) -> Unit, val drain: () -> Unit, val close: () -> String)

private fun logback(async: Int?, keepAll: Boolean, file: String): Subject {
    val ctx = LoggerContext().apply { mdcAdapter = org.slf4j.MDC.getMDCAdapter() }
    val enc = PatternLayoutEncoder().apply { context = ctx; pattern = "%d %-5level [%thread] %logger [%X{requestId} %X{user}] - %msg%n%ex"; start() }
    val fa = FileAppender<ILoggingEvent>().apply { context = ctx; this.file = file; encoder = enc; start() }
    val aa = async?.let { q -> AsyncAppender().apply { context = ctx; if (q > 0) queueSize = q; if (keepAll) discardingThreshold = 0; maxFlushTime = 0; addAppender(fa); start() } }
    val log = ctx.getLogger("orders.Bench").apply { addAppender(aa ?: fa); level = ch.qos.logback.classic.Level.INFO; isAdditive = false }
    return Subject({ log.info("order placed items={}", it) }, { log.debug("order placed items={}", it) },
        { while (aa != null && aa.numberOfElementsInQueue > 0) Thread.sleep(1) }, { val st = ctx.statusManager.copyOfStatusList.filter { it.level > 0 }.take(3); ctx.stop(); st.joinToString() })
}

private fun kern(sink: LogSink, wrap: Boolean = false): Subject {
    val logger = Logger()
    logger.configure { LoggerConfig(listOf(ConfiguredSink(sink))) }.onError { error("$it") }
    val log = logger.tag("orders.Bench").let { if (wrap) it.withContext() else it }
    return Subject({ log.i { "order placed items=$it" } }, { log.d { "order placed items=$it" } }, { logger.flush(30.seconds).onError {} },
        { logger.close(30.seconds).let { r -> if (r is Result.Error) r.error.errors.toString() else "" } })
}

private val const = mapOf("requestId" to "r1", "user" to "ada", "thread" to "main")
private fun fieldsWays(file: String, way: String): Subject {
    val logger = Logger()
    logger.configure { LoggerConfig(listOf(ConfiguredSink(FileSink(KPath(file), format = fileFormat, drop = DropPolicy.Wait(10.seconds))))) }.onError { error("$it") }
    val plain = logger.tag("orders.Bench"); val block = plain.fields { const }
    val on: (Int) -> Unit = when (way) {
        "ways-none" -> { i -> plain.i { "order placed items=$i" } }
        "ways-block" -> { i -> block.i { "order placed items=$i" } }
        "ways-newmap" -> { val b = plain.fields { mapOf("requestId" to "r1", "user" to "ada", "thread" to "main") }; { i -> b.i { "order placed items=$i" } } }
        "ways-mdc" -> { val b = plain.fields { org.slf4j.MDC.getCopyOfContextMap().orEmpty() }; { i -> b.i { "order placed items=$i" } } }
        "ways-manual" -> { i -> logger.log("orders.Bench", LogLevel.INFO, fields = org.slf4j.MDC.getCopyOfContextMap().orEmpty() + ("thread" to Thread.currentThread().name)) { "order placed items=$i" } }
        "ways-both" -> { val b = plain.withContext(); { i -> b.i { "order placed items=$i" } } }
        "ways-call" -> { i -> plain.i("requestId" to "r1", "user" to "ada", "thread" to "main") { "order placed items=$i" } }
        else -> { i -> logger.log("orders.Bench", LogLevel.INFO, fields = const) { "order placed items=$i" } }
    }
    return Subject(on, { i -> block.d { "x$i" } }, { logger.flush(30.seconds).onError {} }, { logger.close(30.seconds).toString() })
}

private fun bridge(file: String): Subject {
    Log.configure { LoggerConfig(listOf(ConfiguredSink(FileSink(KPath(file), format = fileFormat, drop = DropPolicy.Wait(10.seconds))))) }.onError { error("$it") }
    val log = org.slf4j.LoggerFactory.getLogger("orders.Bench")
    return Subject({ log.info("order placed items={}", it) }, { log.debug("order placed items={}", it) }, { Log.flush(30.seconds).onError {} }, { Log.close(30.seconds).toString() })
}

private fun burst(threads: Int, each: Int, call: (Int) -> Unit): Pair<Double, Double> {
    if (threads == 1) { val t = System.nanoTime(); for (i in 0 until each) call(i); val d = System.nanoTime() - t; return d.toDouble() / each to d.toDouble() }
    val go = CountDownLatch(1); val spent = LongArray(threads)
    val ts = List(threads) { n -> thread { go.await(); val t = System.nanoTime(); for (i in 0 until each) call(i); spent[n] = System.nanoTime() - t } }
    val t = System.nanoTime(); go.countDown(); ts.forEach { it.join() }
    return spent.average() / each to (System.nanoTime() - t).toDouble()
}

object Bench {
    @JvmStatic fun main(args: Array<String>) {
        val file = "bench.log"; File(file).delete()
        val s = when (args[0]) {
            "logback-sync" -> logback(null, true, file)
            "logback-async" -> logback(0, false, file)
            "logback-async-keep" -> logback(0, true, file)
            "logback-async-10k-keep" -> logback(10_000, true, file)
            "kern-default" -> kern(FileSink(KPath(file)))
            "kern-wait" -> kern(FileSink(KPath(file), drop = DropPolicy.Wait(10.seconds)))
            "kern-wait-rolling" -> kern(FileSink(KPath(file), drop = DropPolicy.Wait(10.seconds), rolling = com.fromwau.kern.logger.file.Rolling(1_000_000_000, 1)))
            "port" -> kern(FileSink(KPath(file), format = fileFormat, drop = DropPolicy.Wait(10.seconds)), wrap = true)
            "bridge" -> bridge(file)
            else -> fieldsWays(file, args[0])
        }
        org.slf4j.MDC.put("requestId", "r1"); org.slf4j.MDC.put("user", "ada")
        fun median(n: Int, f: () -> Double) = List(n) { f() }.sorted()[n / 2]
        val first = System.nanoTime(); s.enabled(0); val firstUs = (System.nanoTime() - first) / 1000
        repeat(20) { burst(1, 2_000_000, s.disabled) }
        val d1 = median(9) { burst(1, 20_000_000, s.disabled).first }
        val d16 = median(9) { burst(16, 5_000_000, s.disabled).first }
        repeat(100) { burst(1, 5000, s.enabled); s.drain() }
        val e1 = median(61) { burst(1, 5000, s.enabled).first.also { s.drain() } }
        val e16 = median(61) { burst(16, 400, s.enabled).first.also { s.drain() } }
        s.drain()
        fun lines() = File(file).inputStream().buffered(1 shl 20).use { i -> val b = ByteArray(1 shl 20); var c = 0L; while (true) { val r = i.read(b); if (r < 0) break; for (k in 0 until r) if (b[k] == 10.toByte()) c++ }; c }
        val out = StringBuilder()
        for (threads in listOf(1, 16)) {
            val before = lines(); val total = 800_000
            val t = System.nanoTime()
            val call = burst(threads, total / threads, s.enabled).first; s.drain()
            val sec = (System.nanoTime() - t) / 1e9
            val got = lines() - before
            out.append(" | flood%d: %.0f ns/call, %.0fk lines/s, missing %d of %d".format(threads, call, got / sec / 1000, total - got, total))
        }
        println("%-23s off1 %.2f off16 %.2f | on1 %.0f on16 %.0f%s %s first=%dus".format(args[0], d1, d16, e1, e16, out, s.close(), firstUs))
        File(file).delete()
    }
}
