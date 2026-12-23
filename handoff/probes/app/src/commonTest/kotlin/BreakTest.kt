import com.fromwau.kern.logger.*
import com.fromwau.kern.logger.test.*
import com.fromwau.kern.result.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest
import kotlin.test.*
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

class BreakTest {
    private var name = ""
    private val t = TimeSource.Monotonic.markNow()
    private fun out(v: Any?) = println("PROBE [$name] ${t.elapsedNow().inWholeMilliseconds}ms $v")
    private fun test(n: String, b: suspend CoroutineScope.() -> Unit) = runTest(timeout = 50.seconds) { name = n; withContext(Dispatchers.Default) { b() } }
    private class Rig(val onFailure: SinkFailure = SinkFailure.Retry(50.milliseconds), capacity: Int = 10_000, timeout: Duration = 200.milliseconds,
                      mask: ((LogEntry) -> LogEntry?)? = null, level: LogLevel = LogLevel.VERBOSE, send: suspend (List<LogEntry>) -> EmptyResult<SinkError>) {
        val calls = mutableListOf<List<String>>()
        val other = TestSink("other")
        val sink = SuspendingSink("remote", onFailure = onFailure, capacity = capacity, batch = 10, gather = 20.milliseconds, timeout = timeout) { e, _ ->
            calls += e.map { it.message }; send(e) }
        val logger = Logger().also { l -> l.configure { LoggerConfig(listOf(
            if (mask == null) ConfiguredSink(sink, SinkConfig(level)) else ConfiguredSink(sink, SinkConfig(level), mask), ConfiguredSink(other, SinkConfig(LogLevel.VERBOSE)))) } }
        val log = logger.tag("a")
        val handle = logger.sinks.value.first()
    }
    private suspend fun moments(kind: String, onFailure: SinkFailure, send: suspend (List<LogEntry>) -> EmptyResult<SinkError>) {
        for (after in listOf(0, 40)) for (how in listOf("flush", "awaitFlushed", "close", "awaitClosed")) {
            val r = Rig(onFailure, send = send)
            repeat(3) { r.log.e { "m$it" } }
            if (after > 0) delay(after.milliseconds)
            val s = TimeSource.Monotonic.markNow()
            val res = when (how) { "flush" -> r.logger.flush(500.milliseconds); "close" -> r.logger.close(500.milliseconds)
                "awaitFlushed" -> r.logger.awaitFlushed(500.milliseconds); else -> r.logger.awaitClosed(500.milliseconds) }
            val took = s.elapsedNow().inWholeMilliseconds
            val callsAt = r.calls.size
            delay(700.milliseconds)
            out("$kind after=$after $how -> $res took=${took}ms calls=$callsAt later=${r.calls.size} dropped=${r.handle.health.value.dropped} queued=${r.handle.queued} next=${r.logger.awaitClosed(100.milliseconds)}")
        }
    }
    @Test fun hangs() = test("hang") { moments("hang/retry", SinkFailure.Retry(50.milliseconds)) { awaitCancellation() } }
    @Test fun fails() = test("fail") { moments("fail/retry", SinkFailure.Retry(50.milliseconds)) { Err(SinkError.Dropped(CollectorError.Offline)) }
        moments("fail/drop", SinkFailure.Drop()) { Err(SinkError.Dropped(CollectorError.Offline)) } }
    @Test fun throws() = test("throw") { moments("throw/drop", SinkFailure.Drop()) { error("client bug") } }
    @Test fun ok() = test("ok") { moments("ok", SinkFailure.Drop()) { delay(5); Ok(Unit) } }
    @Test fun late() = test("late") {
        var n = 0; val took = mutableListOf<String>()
        val r = Rig { e -> took += e.map { it.message }; if (n++ == 0) withContext(NonCancellable) { delay(300) } ; Ok(Unit) }
        r.log.e { "m0" }; delay(30); r.log.e { "m1" }
        out("${r.logger.awaitFlushed()} server took $took health=${r.handle.health.value}")
    }
    @Test fun revokeMidBatch() = test("revoke") {
        val delivered = mutableListOf<String>()
        val r = Rig(timeout = 2.seconds) { e -> delay(300); delivered += e.map { it.message }; Ok(Unit) }
        repeat(25) { r.log.e { "m$it" } }; delay(100)
        r.logger.configure { c -> c.copy(sinks = c.sinks.drop(1)) }
        out("delivered at revoke=${delivered.size} state=${r.handle.state.value} queued=${r.handle.queued}")
        r.log.e { "after revoke" }
        out("flush ${r.logger.awaitFlushed()} delivered=${delivered.size} after=${"after revoke" in delivered} state=${r.handle.state.value}")
        // the user says no: throw away what waits
        val d2 = mutableListOf<String>()
        val q = Rig(timeout = 2.seconds) { e -> delay(300); d2 += e.map { it.message }; Ok(Unit) }
        repeat(25) { q.log.e { "m$it" } }; delay(100)
        q.logger.configure { c -> c.copy(sinks = c.sinks.map { if (it.sink === q.sink) ConfiguredSink(it.sink, it.config) { null } else it }) }
        q.logger.configure { c -> c.copy(sinks = c.sinks.drop(1)) }
        out("skip-all then remove: ${q.logger.awaitFlushed()} delivered=${d2.size} health=${q.handle.health.value}")
    }
    @Test fun revokeOffline() = test("revokeOffline") {
        val r = Rig { Err(SinkError.Dropped(CollectorError.Offline)) }
        repeat(5) { r.log.e { "m$it" } }; delay(100)
        r.logger.configure { c -> c.copy(sinks = c.sinks.drop(1)) }
        val at = r.calls.size
        out("flush ${r.logger.awaitFlushed(1.seconds)}"); delay(5.seconds)
        out("tries after revoke=${r.calls.size - at} state=${r.handle.state.value} flush=${r.logger.awaitFlushed()} close=${r.logger.awaitClosed()}")
    }
    @Test fun maskThrows() = test("mask") {
        val got = mutableListOf<String>()
        val r = Rig(mask = { e -> if ("bad" in e.message) error("cannot mask ${e.message}") else e.copy(message = e.message.uppercase()) }) { e -> got += e.map { it.message }; Ok(Unit) }
        r.log.e { "ok1" }; r.log.e { "bad 0170 1234567" }; r.log.e { "bad again" }; r.log.e { "ok2" }
        out("${r.logger.awaitFlushed()} got=$got")
        out("others=${r.other.received.map { "${it.tag}: ${it.message} / ${it.throwable?.message}" }} health=${r.handle.health.value}")
        out("close=${r.logger.awaitClosed()} got=$got")
    }
    /** Two remote sinks, each masked: does the text of a mask that throws in one reach the other? */
    @Test fun maskThrowLeaksToOtherRemote() = test("maskleak") {
        val got = mutableListOf<LogEntry>()
        val l = Logger()
        l.configure { LoggerConfig(listOf(
            ConfiguredSink(LogSink("a") { _, _ -> Ok(Unit) }, SinkConfig(LogLevel.ERROR)) { e -> error("cannot mask ${e.message}") },
            ConfiguredSink(LogSink("b") { e, _ -> got += e; Ok(Unit) }, SinkConfig(LogLevel.ERROR)) { e -> if (e.tag == "chat") null else e })) }
        l.tag("chat").e { "secret text" }; l.awaitFlushed()
        out("b got ${got.map { "${it.tag}: ${it.message} ${it.throwable?.message}" }}")
    }
    @Test fun flood() = test("flood") {
        for (lvl in listOf(LogLevel.VERBOSE)) {
            val got = mutableListOf<LogEntry>()
            val r = Rig(capacity = 500, level = lvl) { e -> got += e; Ok(Unit) }
            val s = TimeSource.Monotonic.markNow()
            repeat(50_000) { i -> if (i == 25_000) r.log.e { "the error" } else r.log.i { "noise" } }
            out("logged in ${s.elapsedNow()} queued=${r.handle.queued}")
            val c = if (true) r.logger.close() else null
            val sync = got.any { it.level == LogLevel.ERROR }
            delay(300)
            out("close=$c error at close=$sync error later=${got.any { it.level == LogLevel.ERROR }} other has error=${r.other.received.any { it.level == LogLevel.ERROR }} warned=${got.filter { it.tag == "kern.logger" }.map { it.message.take(40) }}")
            out("closed again=${r.logger.awaitClosed()}")
        }
    }
    @Test fun pageHide() = test("pagehide") {
        for (gather in listOf(true, false)) { val r = Rig { Ok(Unit) }
        r.log.e { "last" }; if (gather) delay(5)
        val f = r.logger.flush(); out("sync flush=$f send started before flush returned=${r.calls.size} other=${r.other.received.size}") }
        val b = Rig { delay(500); Ok(Unit) }
        repeat(25) { b.log.e { "m$it" } }
        out("25 entries, batch 10, slow: close=${b.logger.close()} calls started=${b.calls.map { it.size }}")
    }
    @Test fun wrapped() = test("wrapped") {
        class W(i: LogSink) : LogSink by i
        val l = Logger(); val c = l.configure { LoggerConfig(listOf(ConfiguredSink(W(SuspendingSink("s") { _, _ -> Ok(Unit) })))) }
        l.tag("a").e { "x" }; out("configure=$c flush=${l.awaitFlushed()} ${l.sinks.value.single().health.value}")
    }
    @Test fun screen() = test("levels") {
        val s = TestSink(); val l = Logger()
        l.configure { LoggerConfig(listOf(ConfiguredSink(s, SinkConfig(LogLevel.WARN, tags = mapOf("chat" to LogLevel.DEBUG))))) }
        val c = l.tag("chat.send").fields { mapOf("req" to 1) }
        c.d("x" to 2) { "a" }; l.tag("other").i { "b" }; l.awaitFlushed()
        out("${s.received} ${c.takes(LogLevel.DEBUG)} ${l.tag("other").takes(LogLevel.INFO)} ${LogFormat.JSON.render(s.received[0])}")
        val j = CoroutineScope(Dispatchers.Default).launch { try { awaitCancellation() } finally { out("cancelled flush=${runCatching { l.awaitFlushed() }}") } }
        delay(20); j.cancelAndJoin()
    }
}
