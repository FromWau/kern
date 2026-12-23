import com.fromwau.kern.logger.*
import com.fromwau.kern.logger.test.*
import com.fromwau.kern.result.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.runTest
import kotlin.test.*
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class FakeCollector(online: Boolean = true) : CollectorApi {
    val online = MutableStateFlow(online)
    val attempts = MutableStateFlow(0)
    val got = MutableStateFlow<List<LogEntry>>(emptyList())
    override suspend fun post(batch: List<LogEntry>): EmptyResult<CollectorError> {
        delay(1)
        attempts.update { it + 1 }
        if (!online.value) return Err(CollectorError.Offline)
        got.update { it + batch }
        return Ok(Unit)
    }
}
data class Message(val from: String, val text: String)

class ChatLoggingTest {
    private val logger = Logger()
    private val server = FakeCollector()
    private val logging = ChatLogging(logger, object : CrashReporting {
        override fun start() = collectorSink(server, capacity = 20, gather = 10.milliseconds, backoff = 50.milliseconds)
    })

    @Test fun loginFailureLogsOnceWithLevel() = runTest { withContext(Dispatchers.Default) {
        val sink = TestSink()
        assertEquals(Ok(Unit), logger.configure { LoggerConfig(listOf(ConfiguredSink(sink, SinkConfig(LogLevel.VERBOSE)))) })
        LoginRepository(logger.tag("Login")) { Err(LoginError.Server(503)) }.login("+49 170 1234567")
        LoginRepository(logger.tag("Login")) { Err(LoginError.WrongPassword) }.login("+49 170 1234567")
        val e = sink.awaitEntry()
        assertEquals(LogLevel.ERROR, e.level); assertEquals(LoginError.Server(503), e.error)
        assertEquals(LogLevel.INFO, sink.awaitEntry().level)
        assertEquals(2, sink.received.size)
    } }

    @Test fun nothingPersonalReachesCollector() = runTest { withContext(Dispatchers.Default) {
        logging.setUp(Build.RELEASE, consent = true)
        val log = logger.tag("Chat")
        val cause = IllegalStateException("could not store ${personal("meet me at noon")}", RuntimeException("+49 170 1234567"))
        log.e(cause, "m" to Message("+491701234567", personal("meet me at noon"))) { "send to +49 170 1234567 failed: ${personal("meet me at noon")}" }
        log.e(LoginError.Locked("+491701234567"), "ids" to listOf(personal("noon"))) { "locked" }
        log.e { error("bad block +491701234567") }
        assertTrue(logging.onBackground())
        val all = server.got.value
        val wire = all.joinToString("\n") { "$it ${it.throwable?.stackTraceToString()} ${it.fields} ${it.error}" }
        println("WIRE $wire".take(1800))
        assertTrue(all.size >= 3)
        assertFalse("noon" in wire); assertFalse("170" in wire)
        assertTrue(logging.screen.entries(flowOf(LogFilter())).first().any { "noon" in it.message })
    } }

    @Test fun offlineKeepsWorstAndSendsLater() = runTest { withContext(Dispatchers.Default) {
        server.online.value = false
        logging.setUp(Build.RELEASE, consent = true)
        val log = logger.tag("Chat")
        log.wtf { "database corrupt" }
        repeat(100) { log.e("n" to it) { "send failed" } }
        println("PROBE offline background: " + logger.awaitFlushed(300.milliseconds))
        server.online.value = true
        withTimeout(5.seconds) { server.got.first { it.isNotEmpty() } }
        println("PROBE back online flush: " + logger.awaitFlushed())
        assertTrue(server.got.value.any { it.message == "database corrupt" })
        println("PROBE got: " + server.got.value.map { "${it.level} ${it.message.take(40)} ${it.fields["n"]}" })
        println("PROBE close: " + logger.awaitClosed())
    } }

    @Test fun screenShowsLast200Live() = runTest { withContext(Dispatchers.Default) {
        logging.setUp(Build.DEBUG, consent = false)
        val filter = MutableStateFlow(LogFilter())
        repeat(300) { logger.tag(if (it % 2 == 0) "A" else "B").i { "m$it" } }
        logger.awaitFlushed()
        val shown = logging.screen.entries(filter)
        assertEquals("m100", shown.first().first().message); assertEquals(200, shown.first().size)
        filter.value = LogFilter("A", LogLevel.WARN)
        assertEquals(0, shown.first().size)
        logger.tag("A").w { "live" }
        assertEquals("live", withContext(Dispatchers.Default) { withTimeout(3.seconds) { shown.first { it.isNotEmpty() } } }.single().message)
    } }

    @Test fun consentOffAndOn() = runTest { withContext(Dispatchers.Default) {
        logging.setUp(Build.RELEASE, consent = false)
        val log = logger.tag("Chat")
        log.e { "no 1" }; logging.grantConsent(); log.e { "yes 1" }; logging.onBackground()
        logging.revokeConsent(); log.e { "no 2" }; logger.awaitFlushed(); logging.grantConsent(); log.e { "yes 2" }
        logging.onBackground()
        assertEquals(listOf("yes 1", "yes 2"), server.got.value.map { it.message })
    } }
}
