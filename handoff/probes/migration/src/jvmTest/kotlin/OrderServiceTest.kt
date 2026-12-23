import com.fromwau.kern.logger.*
import com.fromwau.kern.logger.test.TestSink
import com.fromwau.kern.result.*
import kotlinx.coroutines.*
import kotlinx.coroutines.slf4j.MDCContext
import org.slf4j.LoggerFactory
import kotlin.concurrent.thread
import kotlin.test.*

class OrderServiceTest {
    private val console = TestSink("console"); private val file = TestSink("file"); private val auditSink = TestSink("audit")
    private val logger = Logger()
    private fun levels(vararg more: Pair<String, LogLevel>) = assertEquals(Ok(Unit), logger.configure { config(mapOf("Orders" to LogLevel.DEBUG) + more, console, file, auditSink) })
    private val service = OrderService(logger.tag("Orders").withContext(), logger.tag("audit").withContext())
    private fun entries(sink: TestSink): List<LogEntry> { assertEquals(Ok(Flushed.FullyWritten), logger.flush()); return sink.received }
    @BeforeTest fun setUp() = levels()
    @AfterTest fun tearDown() = assertEquals(Ok(Unit), logger.close())

    @Test fun `an order goes to the audit log only there with request and user`() {
        service.handle("r1", "ada", listOf("a", "b"))
        val audit = entries(auditSink).single()
        assertEquals(listOf("order placed items=2", "r1", "ada"), listOf(audit.message, audit.fields["requestId"], audit.fields["user"]))
        for (sink in listOf(console, file)) assertEquals(listOf("handling 2 items for ada"), entries(sink).map { it.message })
    }
    @Test fun `a failed order logs the exception with its cause and no audit line`() {
        service.handle("r1", "ada", listOf(" "))
        assertEquals("stock db timeout", entries(file).last().throwable?.cause?.message)
        assertTrue(entries(auditSink).isEmpty())
    }
    @Test fun `a suspicious item carries the marker`() {
        service.handle("r1", "ada", listOf("!x"))
        assertEquals("SECURITY", entries(file).single { it.level == LogLevel.WARN }.fields["marker"])
    }
    @Test fun `levels change per name at runtime`() {
        val pool = logger.tag("com.zaxxer.hikari.Pool")
        pool.d { fail("built") }; levels("com.zaxxer" to LogLevel.DEBUG); assertTrue(pool.takes(LogLevel.DEBUG)); pool.d { "on" }
        levels(); pool.d { fail("built") }
        assertEquals(listOf("on"), entries(file).map { it.message })
    }
    @Test fun `request id follows a coroutine`() = runBlocking {
        val log = logger.tag("c").withContext()
        List(50) { i -> launch(Dispatchers.Default + MDCContext(mapOf("requestId" to "c$i"))) { delay(1); withContext(Dispatchers.IO) { log.i { "c$i" } } } }.joinAll()
        assertEquals(50, entries(file).onEach { assertEquals(it.message, it.fields["requestId"]) }.size)
    }
    @Test fun `a library line reaches the sinks through SLF4J`() {
        val sink = TestSink("global"); assertEquals(Ok(Unit), Log.configure { LoggerConfig(listOf(ConfiguredSink(sink))) })
        LoggerFactory.getLogger("com.zaxxer.Pool").info("up {}", 3)
        assertEquals("up 3", runBlocking { sink.awaitEntry() }.message)
    }
    @Test fun `an interrupted thread still flushes and closes`() {
        val out = mutableListOf<Any>(); val slow = LogSink("slow") { _, _ -> Thread.sleep(1); Ok(Unit) }; val l = Logger(); l.configure { LoggerConfig(listOf(ConfiguredSink(slow))) }.onError { fail() }
        thread { repeat(200) { l.tag("t").i { "x" } }; Thread.currentThread().interrupt(); out += l.flush(); repeat(200) { l.tag("t").i { "x" } }; out += l.close() }.join()
        assertEquals(listOf<Any>(Ok(Flushed.FullyWritten), Ok(Unit)), out)
    }
}
