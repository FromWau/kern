import com.fromwau.kern.logger.*
import com.sun.net.httpserver.HttpServer
import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import kotlinx.coroutines.*
import kotlinx.coroutines.slf4j.MDCContext
import org.apache.hc.client5.http.classic.methods.HttpGet
import org.apache.hc.client5.http.impl.classic.HttpClients
import org.slf4j.LoggerFactory
import org.slf4j.MDC
import java.net.InetSocketAddress
import kotlin.concurrent.thread

@Volatile var stopping = false
val stopped = java.util.concurrent.CountDownLatch(1)

private val base = mapOf("LegacyOrders" to LogLevel.DEBUG)

fun setLevel(kern: Boolean, name: String, debug: Boolean) {
    if (kern) Logging.levels(if (debug) base + (name to LogLevel.DEBUG) else base)
    else (LoggerFactory.getLogger(name) as ch.qos.logback.classic.Logger).level = if (debug) ch.qos.logback.classic.Level.DEBUG else null
}

/** old: LegacyOrders on Logback. bridge: LegacyOrders unchanged on the SLF4J bridge. new: OrderService. */
fun main(args: Array<String>) {
    val mode = args[0]
    val kern = mode != "old"
    val legacy = LegacyOrders()
    if (kern) Logging.levels(base)
    val handle: (String, String, List<String>) -> Unit =
        if (mode == "new") OrderService(Log.tag("LegacyOrders").withContext(), Log.tag("audit"))::handle else legacy::handle
    if (System.getProperty("graceful") != null) Runtime.getRuntime().addShutdownHook(Thread {
        stopping = true; stopped.await()
        if (kern) Logging.close() else (LoggerFactory.getILoggerFactory() as ch.qos.logback.classic.LoggerContext).stop()
    }) else if (kern) Runtime.getRuntime().addShutdownHook(Thread { Logging.close() })
    when (args[1]) {
        "compare" -> {
            fun items(i: Int) = List(i % 5) { k -> when { i % 7 == 0 && k == 2 -> ""; i % 11 == 0 -> "!item$k"; else -> "item$k" } }
            repeat(500) { handle("r$it", "user${it % 9}", items(it)) }
            List(8) { t -> thread(name = "worker-$t") { repeat(500) { handle("t$t-$it", "u$t", items(it)) } } }.forEach { it.join() }
            thirdParty(kern)
            coroutines(handle)
            Thread.sleep(1500)
        }
        "kill" -> kill(handle)
    }
}

private fun thirdParty(kern: Boolean) {
    val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    server.createContext("/") { it.sendResponseHeaders(204, -1); it.close() }
    server.start()
    val config = HikariConfig().apply { jdbcUrl = "jdbc:h2:mem:x"; maximumPoolSize = 1; poolName = "orders-pool" }
    MDC.put("requestId", "db-1")
    HikariDataSource(config).use { pool -> pool.connection.use { it.createStatement().execute("select 1") } }
    fun get() = HttpClients.createDefault().use { client -> client.execute(HttpGet("http://127.0.0.1:${server.address.port}/")) { it.code } }
    get()
    setLevel(kern, "org.apache.hc", true)
    get()
    setLevel(kern, "org.apache.hc", false)
    get()
    MDC.clear()
    server.stop(0)
}

private fun coroutines(handle: (String, String, List<String>) -> Unit) = runBlocking {
    val log = LoggerFactory.getLogger("coro.Worker")
    List(50) { i ->
        launch(Dispatchers.Default + MDCContext(mapOf("requestId" to "c$i", "user" to "cu"))) {
            log.info("before")
            delay(5)
            withContext(Dispatchers.IO) { log.info("after hop") }
        }
    }.joinAll()
}

private fun kill(handle: (String, String, List<String>) -> Unit) {
    val log = LoggerFactory.getLogger("kill")
    val count = java.io.RandomAccessFile("count", "rw").channel.map(java.nio.channels.FileChannel.MapMode.READ_WRITE, 0, 8)
    var n = 0L
    val end = System.nanoTime() + 20_000_000_000
    while (System.nanoTime() < end && !stopping) { log.info("line {}", n); n++; count.putLong(0, n); if (System.getProperty("pace") != null && n % 20 == 0L) Thread.sleep(1) }
    stopped.countDown()
}
