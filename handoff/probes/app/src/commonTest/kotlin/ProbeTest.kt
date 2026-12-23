import com.fromwau.kern.logger.*
import com.fromwau.kern.logger.test.*
import com.fromwau.kern.result.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest
import kotlin.test.*
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class ProbeTest {
    private fun out(v: Any?) = println("PROBE2 $v")
    private fun real(b: suspend CoroutineScope.() -> Unit) = runTest(timeout = 50.seconds) { withContext(Dispatchers.Default) { b() } }
    private fun loggerOf(s: LogSink, f: ((LogEntry) -> LogEntry?)? = null) = Logger().also { it.configure { LoggerConfig(listOf(if (f == null) ConfiguredSink(s) else ConfiguredSink(s, SinkConfig(), f))) } }
    private fun sink(gather: Int = 10, to: Int = 200, send: suspend (List<LogEntry>) -> EmptyResult<SinkError>) =
        SuspendingSink("remote", onFailure = SinkFailure.Retry(50.milliseconds), batch = 10, gather = gather.milliseconds, timeout = to.milliseconds) { e, _ -> send(e) }

    @Test fun lateAnswer() = real {
        val server = mutableListOf<String>(); var n = 0
        val l = loggerOf(sink { e -> server += e.map { it.message }; if (n++ == 0) delay(400); Ok(Unit) })
        l.tag("a").e { "m0" }; delay(50); l.tag("a").e { "m1" }
        out("late first=${l.awaitFlushed()}"); out("late then=${l.awaitFlushed()} server=$server close=${l.awaitClosed()}")
    }
    @Test fun poison() = real {
        val server = mutableListOf<String>(); var calls = 0
        val l = loggerOf(sink { e -> calls++; if (e.any { "poison" in it.message }) Err(SinkError.Dropped(CollectorError.Offline)) else { server += e.map { it.message }; Ok(Unit) } })
        l.tag("a").e { "poison" }; delay(50); repeat(3) { l.tag("a").e { "good$it" } }; delay(1000)
        out("poison calls=$calls server=$server queued=${l.sinks.value[0].queued} dropped=${l.sinks.value[0].health.value.dropped}"); l.awaitClosed(100.milliseconds)
    }
    @Test fun revokeThenOnline() = real {
        val server = mutableListOf<String>(); var online = false
        val l = loggerOf(sink { e -> if (!online) Err(SinkError.Dropped(CollectorError.Offline)) else { server += e.map { it.message }; Ok(Unit) } })
        repeat(3) { l.tag("a").e { "m$it" } }; delay(50)
        l.configure { c -> c.copy(sinks = c.sinks.map { ConfiguredSink(it.sink, it.config) { null } }) }
        l.configure { LoggerConfig(emptyList()) }
        out("revoked ${l.awaitFlushed(200.milliseconds)}"); online = true; delay(500); out("sent after revoke with skip-all function=$server")
    }
    @Test fun revokeThenClose() = real {
        val server = mutableListOf<String>()
        val l = loggerOf(sink(to = 1000) { e -> delay(300); server += e.map { it.message }; Ok(Unit) })
        repeat(25) { l.tag("a").e { "m$it" } }; delay(50)
        l.configure { LoggerConfig(emptyList()) }
        out("revoke, close(100ms)=${l.awaitClosed(100.milliseconds)} server=${server.size}"); delay(1500); out("later server=${server.size} close=${l.awaitClosed()}")
    }
    private fun deep(n: Int, f: () -> Unit): Int = try { deep(n + 1, f) + 1 } catch (e: Throwable) { f(); throw e }
}
