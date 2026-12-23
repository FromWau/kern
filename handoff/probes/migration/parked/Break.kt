import com.fromwau.kern.logger.*
import com.fromwau.kern.logger.file.FileSink
import com.fromwau.kern.path.Path as KPath
import com.fromwau.kern.result.*
import kotlinx.coroutines.*
import java.io.File
import kotlin.concurrent.thread
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTimedValue

object Break {
    private fun fileLogger(f: String, format: LogFormat = LogFormat.TEXT, cap: Int = 10_000, retry: Boolean = true): Logger {
        File(f).delete()
        return Logger().also { l -> l.configure { LoggerConfig(listOf(ConfiguredSink(FileSink(KPath(f), format = format, capacity = cap,
            onFailure = if (retry) SinkFailure.Retry() else SinkFailure.Drop())))) }.onError { println("cfg $it") } }
    }
    private fun deep(n: Int): Int = deep(n + 1) + 1
    private fun show(name: String, f: () -> Any?) {
        println("== $name")
        val r = try { val (v, t) = measureTimedValue(f); "$v in $t" } catch (e: Throwable) { "THROWS $e" }
        println(r.take(900))
    }
    @JvmStatic fun main(a: Array<String>) {
        show("message lambda thread, field snapshot") {
            val l = fileLogger("b1.log"); var th = ""; val m = mutableMapOf<String, Any?>("k" to 1)
            l.log("t", LogLevel.INFO, fields = m) { th = Thread.currentThread().name; "x" }; m["k"] = 2; m["z"] = 3; l.close(); "$th ${File("b1.log").readText()}"
        }
        for (f in LogFormat.entries) show("injection $f") {
            val l = fileLogger("b2.log", f)
            l.tag("T\nag").i("user" to "x\n2026-12-22T00:00:00.000+01:00 ERROR   audit - forged", "a b" to "c d=e", "timestamp" to 1) { "bad\n2026-12-22T00:00:00.000+01:00 ERROR   audit - forged\u001b[31m\r\u0000\uD800" }
            l.close(); File("b2.log").readText()
        }
        show("cyclic cause, bad throwable") {
            val l = fileLogger("b3.log"); val x = RuntimeException("a"); val y = RuntimeException("b", x); x.initCause(y)
            l.tag("t").e(x) { "cyc" }
            l.tag("t").e(object : RuntimeException() { override val message: String get() = error("boom") }) { "badmsg" }
            l.tag("t").i { deep(0).toString() }
            l.tag("t").i { "after" }
            val c = l.close(); "$c lines=${File("b3.log").readLines().size} " + File("b3.log").readLines().filter { it.startsWith("20") }
        }
        show("interrupted caller: log, close") {
            val l = fileLogger("b4.log"); var r: Any? = null
            thread { Thread.currentThread().interrupt(); repeat(1000) { l.tag("t").i { "$it" } }; r = l.close(); r = "$r interrupted=${Thread.currentThread().isInterrupted}" }.join()
            "$r lines=${File("b4.log").readLines().size}"
        }
        show("log after close") { val l = fileLogger("b5.log"); l.close(); l.tag("t").i { "late" }; Thread.sleep(200); File("b5.log").readText() + l.close() }
        show("IO dispatcher saturated") {
            val gate = CompletableDeferred<Unit>(); val s = CoroutineScope(Dispatchers.IO); repeat(200) { s.launch { runBlocking { gate.await() } } }
            Thread.sleep(200); val l = fileLogger("b6.log"); l.tag("t").i { "x" }; val r = l.close(); gate.complete(Unit); r
        }
        show("configure in a message lambda") {
            val l = fileLogger("b7.log"); val r = arrayOfNulls<Any>(2)
            val t = thread(isDaemon = true) { l.tag("t").i { r[0] = l.configure { it }; l.tag("t").i { "inner" }; r[1] = l.flush(); "outer" } }; t.join(8000)
            "alive=${t.isAlive} ${r.toList()} ${l.close()} ${File("b7.log").readText()}"
        }
        show("log inside configure lambda") {
            val l = fileLogger("b8.log"); val t = thread(isDaemon = true) { l.configure { c -> l.tag("t").i { "in configure" }; c } }; t.join(5000); "alive=${t.isAlive} ${l.close()}"
        }
        show("unwritable, Retry close") { val l = Logger(); l.configure { LoggerConfig(listOf(ConfiguredSink(FileSink(KPath("/proc/nope/x.log"))))) }.onError { println(it) }; l.tag("t").i { "x" }; l.close() }
        show("100k virtual threads") {
            val l = fileLogger("b9.log", cap = 200_000)
            Thread.ofVirtual().let { v -> List(100_000) { i -> v.start { l.tag("t").i { "$i" } } } }.forEach { it.join() }
            "${l.close(30.seconds)} lines=${File("b9.log").readLines().size}"
        }
        show("order of timestamps, 16 threads") {
            val l = fileLogger("b10.log", LogFormat.JSON, cap = 200_000)
            List(16) { t -> thread { repeat(5000) { l.tag("t$t").i { "$it" } } } }.forEach { it.join() }; l.close(30.seconds)
            val ts = File("b10.log").readLines().map { it.substring(14, 44) }; "out of order: ${ts.zipWithNext().count { (p, n) -> n < p }} of ${ts.size}"
        }
        show("rename every 50 ms while logging") {
            val d = File("rot").apply { deleteRecursively(); mkdirs() }; val l = fileLogger("rot/a.log", cap = 100_000)
            var on = true; val t = thread { var i = 0; while (on) { Thread.sleep(50); File("rot/a.log").renameTo(File("rot/a.${i++}")) } }
            var n = 0; val end = System.nanoTime() + 3_000_000_000; while (System.nanoTime() < end) { repeat(50) { l.tag("t").i { "n=${n++};" } }; Thread.sleep(1) }
            on = false; t.join(); val r = l.close(); val got = d.listFiles()!!.flatMap { it.readLines() }.size; "$r logged=$n got=$got files=${d.list()!!.size}"
        }
        show("rolling by delegation: close, rename, write") {
            val d = File("rot2").apply { deleteRecursively(); mkdirs() }; val file = FileSink(KPath("rot2/a.log"))
            var i = 0; var c = 0
            val s = object : LogSink by file { override fun write(entry: LogEntry, config: SinkConfig): EmptyResult<SinkError> { if (++c % 1000 == 0) { file.close(); File("rot2/a.log").renameTo(File("rot2/a.${i++}")) }; return file.write(entry, config) } }
            val l = Logger(); l.configure { LoggerConfig(listOf(ConfiguredSink(s))) }.onError { println(it) }
            repeat(9000) { l.tag("t").i { "$it" } }; val r = l.close(30.seconds); "$r got=${d.listFiles()!!.sumOf { it.readLines().size }} files=${d.list()!!.size}"
        }
        show("flood default, isError") { val l = fileLogger("b11.log"); repeat(200_000) { l.tag("t").i { "$it" } }; "${l.flush()} ${l.sinks.value[0].health.value} ${File("b11.log").readLines().filter { "dropped" in it }}" }
        System.exit(0)
    }
}
