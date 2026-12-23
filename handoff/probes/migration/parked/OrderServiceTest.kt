import com.fromwau.kern.logger.*
import com.fromwau.kern.logger.test.TestSink
import com.fromwau.kern.result.*
import kotlinx.coroutines.*
import kotlinx.coroutines.slf4j.MDCContext
import org.slf4j.MDC
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.FileTime
import java.time.*
import java.util.zip.GZIPInputStream
import kotlin.concurrent.thread
import kotlin.test.*
import kotlin.time.toKotlinInstant

class OrderServiceTest {
    private val main = TestSink("main")
    private val auditSink = TestSink("audit")
    private val levels = Levels(LogLevel.INFO, "Orders" to LogLevel.DEBUG)
    private val logging = Logging(listOf(main), listOf(auditSink), levels)
    private val service = OrderService(logging.logger("Orders"), logging.logger("audit"))

    private fun entries(sink: TestSink): List<LogEntry> { assertEquals(Ok(Flushed.FullyWritten), logging.main.flush()); assertEquals(Ok(Flushed.FullyWritten), logging.audit.flush()); return sink.received }

    @Test fun `an order goes to the audit log only there with request and user`() {
        service.handle("r1", "ada", listOf("a", "b"))
        val audit = entries(auditSink).single()
        assertEquals("order placed items=2", audit.message)
        assertEquals("r1" to "ada", audit.fields["requestId"] to audit.fields["user"])
        assertEquals(listOf("handling 2 items for ada"), entries(main).map { it.message })
        assertNull(MDC.get("requestId"))
    }

    @Test fun `a failed order logs the exception with its cause and no audit line`() {
        service.handle("r1", "ada", listOf(" "))
        val e = entries(main).last()
        assertEquals(LogLevel.ERROR, e.level)
        assertEquals("stock db timeout", e.throwable?.cause?.message)
        assertTrue(entries(auditSink).isEmpty())
    }

    @Test fun `a suspicious item carries the marker`() {
        service.handle("r1", "ada", listOf("!x"))
        assertEquals("SECURITY", entries(main).single { it.level == LogLevel.WARN }.fields["marker"])
    }

    @Test fun `levels change per name at runtime`() {
        val pool = logging.logger("com.zaxxer.hikari.Pool")
        pool.debug { fail("built") }
        levels.set("com.zaxxer", LogLevel.DEBUG); pool.debug { "on" }
        levels.set("com.zaxxer", null); pool.debug { fail("built") }
        assertEquals(listOf("on"), entries(main).map { it.message })
    }

    @Test fun `request id follows a coroutine`() = runBlocking {
        val log = logging.logger("c")
        List(50) { i -> launch(Dispatchers.Default + MDCContext(mapOf("requestId" to "c$i"))) { delay(1); withContext(Dispatchers.IO) { log.info { "c$i" } } } }.joinAll()
        val got = entries(main)
        assertEquals(50, got.size)
        got.forEach { assertEquals(it.message, it.fields["requestId"]) }
    }

    @Test fun `rolls by size and day, compresses, deletes old`() {
        val dir = Files.createTempDirectory(File("build").toPath(), "roll")
        val old = dir.resolve("o.2026-01-01.0.log.gz").also { Files.write(it, byteArrayOf(1)); Files.setLastModifiedTime(it, FileTime.from(Instant.now().minus(Duration.ofDays(20)))) }
        val sink = PatternFileSink("f", dir.resolve("o.log"), auditPattern, Rolling({ d, i -> dir.resolve("o.$d.$i.log.gz") }, 1000, 14, 1 shl 20))
        val logger = Logger()
        assertEquals(Ok(Unit), logger.configure { LoggerConfig(listOf(ConfiguredSink(sink))) })
        repeat(100) { i -> logger.log("t", LogLevel.INFO) { "line $i" } }
        logger.log("t", LogLevel.INFO, at = Instant.now().plus(Duration.ofDays(1)).toKotlinInstant()) { "tomorrow" }
        assertEquals(Ok(Unit), logger.close())
        val gz = dir.toFile().listFiles()!!.filter { it.name.endsWith(".gz") }
        assertFalse(Files.exists(old))
        assertEquals(100, gz.sumOf { f -> GZIPInputStream(f.inputStream()).bufferedReader().readLines().size })
        assertTrue(dir.resolve("o.log").toFile().readText().endsWith("tomorrow\n"))
    }

    @Test fun `FINDING an interrupted thread still flushes and closes`() {
        val out = mutableListOf<String>()
        for (call in listOf("flush", "close")) {
            val l = Logger(); val slow = LogSink("slow") { _, _ -> Thread.sleep(1); Ok(Unit) }
            l.configure { LoggerConfig(listOf(ConfiguredSink(slow))) }.onError { fail() }
            thread { repeat(200) { l.tag("t").i { "x" } }; Thread.currentThread().interrupt(); out += "$call ${if (call == "flush") l.flush() else l.close()}" }.join()
        }
        println(out); assertTrue(out[1].contains("Success"), out.toString())
    }
}
