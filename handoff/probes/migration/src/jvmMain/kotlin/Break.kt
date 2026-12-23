import com.fromwau.kern.logger.*
import com.fromwau.kern.logger.file.FileSink
import com.fromwau.kern.logger.file.Rolling
import com.fromwau.kern.path.Path as KPath
import com.fromwau.kern.result.*
import org.slf4j.LoggerFactory
import org.slf4j.MDC
import org.slf4j.MarkerFactory
import java.io.File
import kotlin.concurrent.thread
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTimedValue

object Break {
    private fun show(name: String, f: () -> Any?) {
        println("== $name")
        println(try { val (v, t) = measureTimedValue(f); "$v in $t" } catch (e: Throwable) { "THROWS $e" }.take(1600))
    }
    private fun of(vararg s: LogSink, level: LogLevel = LogLevel.VERBOSE) = Logger().also { l -> l.configure { LoggerConfig(s.map { ConfiguredSink(it, SinkConfig(level)) }) }.onError { println("cfg $it") } }
    class Lib { val log = LoggerFactory.getLogger("lib.InToString"); override fun toString(): String { log.info("inside toString"); return "lib" } }
    @JvmStatic fun main(a: Array<String>) {
        val got = java.util.Collections.synchronizedList(mutableListOf<LogEntry>())
        val rec = LogSink("rec", capacity = 100_000) { e, _ -> got += e; Ok(Unit) }
        fun global(vararg more: ConfiguredSink) = Log.configure { LoggerConfig(listOf(ConfiguredSink(rec, SinkConfig(LogLevel.VERBOSE))) + more) }.onError { println("cfg $it") }
        fun take(): String { Log.flush().onError { println("flush $it") }; return got.toList().also { got.clear() }.joinToString("\n") { "${it.level} ${it.tag} |${it.message}| ${it.fields} ${it.throwable}" } }
        global()
        val s = LoggerFactory.getLogger("lib.A")
        show("slf4j formats") {
            s.info("one {} two {}", 1); s.info("one {}", 1, 2, 3); s.info("none", 1); s.info("esc \\{} {}", 1); s.info(null as String?); s.info("arr {}", intArrayOf(1, 2)); s.info("null arr {}", *arrayOfNulls<Any>(1))
            s.info("ex {}", RuntimeException("x")); s.info("ex {} {}", 1, RuntimeException("x")); s.info("bad {}", object { override fun toString(): String = error("t") }); s.info("nested {}", Lib()); take()
        }
        show("slf4j markers") {
            val p = MarkerFactory.getMarker("P"); val c = MarkerFactory.getMarker("C"); p.add(c); val cyc = MarkerFactory.getDetachedMarker("X"); cyc.add(p)
            s.warn(p, "nested"); s.warn(null as org.slf4j.Marker?, "null marker"); s.atInfo().addMarker(p).addMarker(cyc).addKeyValue("marker", "kv").addKeyValue("k", null as Any?).addKeyValue("k", 2).log("fluent {}", 1); s.atInfo().setMessage { "sup" }.addArgument(1).setCause(RuntimeException("c")).log(); s.isDebugEnabled(p).toString() + "\n" + take()
        }
        show("slf4j mdc") {
            MDC.put("marker", "mdc"); MDC.put("n", null); MDC.pushByKey("st", "1"); MDC.pushByKey("st", "2"); s.info("m"); val m = MDC.getCopyOfContextMap()
            thread { s.info("child") }.join(); MDC.putCloseable("tmp", "v").use { s.info("tmp") }; MDC.clear(); s.info("cleared"); "$m\n" + take()
        }
        show("MDC cost") {
            MDC.put("requestId", "r"); MDC.put("user", "u"); var x = 0
            fun t(f: () -> Int): Long { repeat(5) { repeat(1_000_000) { x += f() } }; val t = System.nanoTime(); repeat(5_000_000) { x += f() }; return (System.nanoTime() - t) / 5_000_000 }
            val r = "copy ${t { MDC.getCopyOfContextMap().size }} ns, get ${t { MDC.get("user").length }} ns, thread ${t { Thread.currentThread().name.length }}, put+remove ${t { MDC.put("z", "1"); MDC.remove("z"); 1 }}"; MDC.clear(); "${MDC.getMDCAdapter().javaClass.simpleName} $r $x"
        }
        show("lib logs during configure and close and entry function") {
            Log.configure { c -> s.info("in configure"); c }.onError { println(it) }
            val closing = object : LogSink { override val name = "closing"; override fun write(entry: LogEntry, config: SinkConfig): EmptyResult<SinkError> { if (!entry.tag.startsWith("loop")) LoggerFactory.getLogger("loop.w").info("from write"); return Ok(Unit) }; override fun close(): EmptyResult<SinkError> { LoggerFactory.getLogger("loop.c").info("from close"); return Ok(Unit) } }
            global(ConfiguredSink(closing, SinkConfig(LogLevel.VERBOSE))); s.info("x"); val r = Log.close(); Thread.sleep(100); "$r\n" + take()
        }
        show("audit apart, routing, slf4j audit") {
            val x = mutableListOf<String>(); val y = mutableListOf<String>(); val l = Logger()
            l.configure { config(mapOf(), LogSink("x") { e, _ -> x += "${e.tag}:${e.message}"; Ok(Unit) }, LogSink("x2") { _, _ -> Ok(Unit) }, LogSink("y") { e, _ -> y += "${e.tag}:${e.message}"; Ok(Unit) }) }.onError { println(it) }
            l.tag("audit").i { "a" }; l.tag("audit.sub").i { "s" }; l.tag("audits").i { "z" }; l.tag("audit").d { "d" }; l.tag("Audit").i { "case" }; l.tag("b").i { "b" }
            l.tag("audit").i { error("boom") }; "${l.close()} main=$x audit=$y"
        }
        show("audit file broken: do others suffer, does audit report") {
            val ok = LogSink("ok") { _, _ -> Ok(Unit) }; val l = Logger()
            l.configure { LoggerConfig(listOf(ConfiguredSink(ok), ConfiguredSink(FileSink(KPath("/proc/nope/a.log"), capacity = 100, drop = DropPolicy.Wait(1.seconds))))) }.onError { println(it) }
            val (_, t) = measureTimedValue { repeat(1000) { l.tag("audit").i { "$it" } } }; "1000 calls took $t; ${l.close(2.seconds)}"
        }
        show("own format: throws, multi-line, null-ish, no escape") {
            File("f.log").delete(); var n = 0
            val l = of(FileSink(KPath("f.log"), format = LogFormat { e -> if (++n == 2) error("fmt") else if (n == 3) "a\nb\r\n" else e.message })); repeat(4) { l.tag("t").i { "m$it\u001b[31m" } }; "${l.close()} ${File("f.log").readText().replace("\u001b", "ESC")}"
        }
        show("rolling under load, 16 threads, keep 200") {
            val d = File("roll").apply { deleteRecursively(); mkdirs() }; val l = of(FileSink(KPath("roll/a.log"), drop = DropPolicy.Wait(10.seconds), rolling = Rolling(100_000, 2000)))
            List(16) { t -> thread { repeat(12_500) { l.tag("t$t").i { "n=$t-$it;" } } } }.forEach { it.join() }; val r = l.close(30.seconds); val fs = d.listFiles()!!; val lines = fs.filter { it.name.startsWith("a.log") }.flatMap { it.readLines() }
            "$r lines=${lines.size} distinct=${lines.map { it.substringAfter("n=") }.toSet().size} files=${fs.size} max=${fs.maxOf { it.length() }}"
        }
        show("two loggers roll one file + external deletes numbered") {
            val d = File("roll2").apply { deleteRecursively(); mkdirs() }; val ls = List(2) { of(FileSink(KPath("roll2/a.log"), name = "f$it", drop = DropPolicy.Wait(10.seconds), rolling = Rolling(1_000_000, 100))) }
            ls.map { l -> thread { repeat(200_000) { l.tag("t").i { "n=${System.identityHashCode(l)}-$it;" } } } }.forEach { it.join() }; val r = ls.map { it.close(30.seconds) }; val fs = d.listFiles()!!.filter { it.name.startsWith("a.log") }; val lines = fs.flatMap { it.readLines() }
            "$r lines=${lines.size} distinct=${lines.map { it.substringAfter("n=") }.toSet().size} files=${fs.size} max=${fs.maxOf { it.length() }}"
        }
        show("roll target is a folder") {
            File("roll3/a.log.1").mkdirs(); File("roll3/a.log").delete(); val l = of(FileSink(KPath("roll3/a.log"), rolling = Rolling(1000, 3))); repeat(500) { l.tag("t").i { "line $it" } }; "${l.close()} lines=${File("roll3/a.log").readLines().size} health=${l.sinks.value[0].health.value}"
        }
        show("interrupted close and flush") {
            val slow = LogSink("slow") { _, _ -> Thread.sleep(1); Ok(Unit) }; val l = of(slow); var r = ""
            thread { repeat(500) { l.tag("t").i { "x" } }; Thread.currentThread().interrupt(); r = "${l.flush()} ${Thread.currentThread().isInterrupted}"; repeat(500) { l.tag("t").i { "x" } }; r += " ${l.close()} ${Thread.currentThread().isInterrupted}" }.join(); r
        }
        show("Wait on interrupted thread") {
            val slow = LogSink("slow", capacity = 10, drop = DropPolicy.Wait(5.seconds)) { _, _ -> Thread.sleep(1); Ok(Unit) }; val l = of(slow)
            thread { Thread.currentThread().interrupt(); repeat(200) { l.tag("t").i { "x" } } }.join(); l.close()
        }
        show("fields{} contention: slow-ish block, 16 threads") {
            val e = java.util.Collections.synchronizedList(mutableListOf<LogEntry>()); val l = of(LogSink("e", capacity = 100_000) { x, _ -> e += x; Ok(Unit) }); val log = l.tag("t").fields { Thread.sleep(10); mapOf("requestId" to "r") }
            List(32) { thread { repeat(5) { log.i { "x" } } } }.forEach { it.join() }; l.close(); "${e.size} entries, without requestId: ${e.count { "requestId" !in it.fields }} ${e.firstOrNull { "requestId" !in it.fields }?.fields}"
        }
        show("fields{} MDC under flood: entries that lost their context") {
            var lost = 0; var n = 0; val l = of(LogSink("e", drop = DropPolicy.Wait(20.seconds)) { x, _ -> n++; if ("requestId" !in x.fields) lost++; Ok(Unit) }); val log = l.tag("t").withContext()
            val r = List(64) { t -> thread { MDC.put("requestId", "r$t"); val junk = ArrayDeque<ByteArray>(); repeat(20_000) { log.i { "x" }; junk.addLast(ByteArray(4000)); if (junk.size > 2500) junk.removeFirst() } } }; r.forEach { it.join() }
            "${l.close(30.seconds)} entries=$n without requestId=$lost"
        }
        show("same, 20k virtual threads") {
            var lost = 0; var n = 0; val l = of(LogSink("e", drop = DropPolicy.Wait(20.seconds)) { x, _ -> n++; if ("requestId" !in x.fields) lost++; Ok(Unit) }); val log = l.tag("t").withContext()
            List(20_000) { t -> Thread.ofVirtual().start { MDC.put("requestId", "r$t"); repeat(10) { log.i { "x" } } } }.forEach { it.join() }; "${l.close(30.seconds)} entries=$n without requestId=$lost"
        }
        show("injection via TEXT") { File("i.log").delete(); val l = of(FileSink(KPath("i.log"))); l.tag("T\nag").i("u" to "x\nERROR forged") { "bad\n2026 ERROR forged\u001b[31m" }; l.tag("t").e(RuntimeException("a\n2026 forged")) { "C:\\x" }; l.close(); File("i.log").readText().lines().filter { "\tat" !in it }.joinToString("\n") }
        show("flood default stderr") { File("fl.log").delete(); val l = of(FileSink(KPath("fl.log"))); repeat(200_000) { i -> if (i % 1000 == 0) l.tag("t").e { "sev $i" } else l.tag("t").i { "x" } }; val r = l.close(); "$r errors kept=${File("fl.log").readLines().count { "sev" in it }} of 200" }
        System.exit(0)
    }
}
