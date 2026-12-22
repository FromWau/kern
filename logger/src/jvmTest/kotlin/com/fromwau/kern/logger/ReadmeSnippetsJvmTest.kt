package com.fromwau.kern.logger

import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.ResultError
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.result.onError
import com.fromwau.kern.terminal.escapeControls
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlinx.coroutines.delay

// The README's snippets, kept here so they compile against the real API and do what the README says.
class ReadmeSnippetsJvmTest {
    private val printed = mutableListOf<String>()

    /** Stands in for the `println` the README's examples call, so a test can read what they print. */
    private fun println(message: String) {
        printed += message
    }

    // Shadows the global Log, so the snippet closes a logger of this test's own.
    @Suppress("PropertyName")
    private val Log = Logger()
    private val log = Log.tag("Scanner")

    @Test
    fun `the quick start logs to the platform sink and closes without losing an entry`() {
        log.i("files" to 412) { "scan complete" }
        log.d { "cache hit" }
        Log.close().onError { failed -> println("log entries lost: ${failed.errors}") }

        assertEquals(emptyList<String>(), printed)
    }

    @Test
    fun `a logger with fields adds the request to what the call passes`() {
        val sink = Recorder()
        Log.configure { LoggerConfig(listOf(ConfiguredSink(sink))) }.assertSuccess()
        val request = Request(id = "r1", user = "ada")

        val log = Log.tag("Checkout").fields { mapOf("request" to request.id) }

        log.i("order" to 7) { "paid" }
        Log.close().assertSuccess()

        assertEquals(listOf<Pair<String, Any?>>("request" to "r1", "order" to 7), sink.entries.single().fields.toList())
    }

    private class Request(val id: String, val user: String)

    context(request: Request)
    private fun TaggedLogger.ofRequest(): TaggedLogger =
        fields { mapOf("request" to request.id, "user" to request.user) }

    context(request: Request)
    private fun pay(order: Int) {
        log.ofRequest().i("order" to order) { "paid" }
    }

    @Test
    fun `a context parameter gives an entry the fields of its request`() {
        val sink = Recorder()
        Log.configure { LoggerConfig(listOf(ConfiguredSink(sink))) }.assertSuccess()

        context(Request("r1", "ada")) { pay(order = 7) }
        Log.close().assertSuccess()

        assertEquals(
            listOf<Pair<String, Any?>>("request" to "r1", "user" to "ada", "order" to 7),
            sink.entries.single().fields.toList(),
        )
    }

    /** Stands in for SLF4J's, whose copy is null while nothing was put. */
    private object MDC {
        val values = ThreadLocal<Map<String, String>?>()

        fun getCopyOfContextMap(): Map<String, String>? = values.get()?.toMap()
    }

    @Test
    fun `fields read from the MDC are those of the thread that logs`() {
        val sink = Recorder()
        Log.configure { LoggerConfig(listOf(ConfiguredSink(sink))) }.assertSuccess()
        val log = Log.tag("Checkout").fields { MDC.getCopyOfContextMap().orEmpty() }

        thread {
            MDC.values.set(mapOf("request" to "r1"))
            log.i { "in a request" }
        }.join()
        log.i { "outside" }
        Log.close().assertSuccess()

        assertEquals(listOf(mapOf<String, Any?>("request" to "r1"), emptyMap()), sink.entries.map { it.fields })
    }

    @Test
    fun `a level per tag logs what its comments say`() {
        val sink = Recorder()
        val config = SinkConfig(
            level = LogLevel.INFO,
            tags = mapOf("net" to LogLevel.DEBUG, "net.http" to LogLevel.WARN),
        )
        Log.configure { it.copy(sinks = listOf(ConfiguredSink(sink, config))) }.assertSuccess()

        Log.tag("net.dns").d { "resolved" }
        Log.tag("net.http").i { "GET /" }
        Log.tag("network").d { "up" }
        Log.close().assertSuccess()

        assertEquals(listOf("resolved"), sink.messages)
    }

    @Test
    fun `a function for one sink skips payments and removes the email`() {
        val file = Recorder("file")
        val plain = Recorder("plain")
        val redacted = ConfiguredSink(file) { entry ->
            if (entry.tag == "payment") null else entry.copy(fields = entry.fields - "email")
        }
        Log.configure { it.copy(sinks = listOf(ConfiguredSink(plain))) }.assertSuccess()
        Log.configure { it.copy(sinks = it.sinks + redacted) }
            .onError { error -> log.w(error) { "no log file" } }

        Log.tag("payment").i { "paid" }
        log.i("email" to "ada@example.org", "id" to 7) { "signed in" }
        Log.close().assertSuccess()

        assertEquals(listOf("signed in"), file.messages)
        assertEquals(mapOf<String, Any?>("id" to 7), file.entries.single().fields)
        assertEquals(listOf("paid", "signed in"), plain.messages)
    }

    private object UploadError {
        data object Refused : ResultError
    }

    /** Stands in for an HTTP client. */
    private class Client {
        val uploads = mutableListOf<List<String>>()

        suspend fun upload(messages: List<String>): Boolean {
            delay(5.milliseconds)
            return uploads.add(messages)
        }
    }

    @Test
    fun `a suspending sink uploads what waits in one call when the logger closes`() {
        val client = Client()
        val remote = SuspendingSink("remote", onFailure = SinkFailure.Retry(5.seconds)) { entries, _ ->
            if (client.upload(entries.map { it.message })) Ok(Unit) else Err(SinkError.Dropped(UploadError.Refused))
        }
        Log.configure { it.copy(sinks = it.sinks + ConfiguredSink(remote)) }
            .onError { error -> log.w(error) { "no remote log" } }

        log.i { "one" }
        log.i { "two" }
        Log.close().assertSuccess()

        assertEquals(listOf(listOf("one", "two")), client.uploads)
    }

    private class Stats(val terms: Int, val bytes: Long)

    @Test
    fun `stats are collected only when a sink takes them`() {
        val sink = Recorder()
        var collected = 0
        val index = object {
            fun collectStats() = Stats(terms = 412, bytes = 1_200L).also { collected++ }
        }
        listOf(LogLevel.INFO, LogLevel.DEBUG).forEach { level ->
            Log.configure { LoggerConfig(listOf(ConfiguredSink(sink, SinkConfig(level)))) }.assertSuccess()

            if (log.takes(LogLevel.DEBUG)) {
                val stats = index.collectStats()
                log.d("terms" to stats.terms, "bytes" to stats.bytes) { "index read" }
            }
        }
        Log.close().assertSuccess()

        assertEquals(1, collected)
        assertEquals(mapOf<String, Any?>("terms" to 412, "bytes" to 1_200L), sink.entries.single().fields)
    }

    private sealed interface DbError : ResultError {
        data class NotFound(val id: Long) : DbError
    }

    private class Users {
        fun find(id: Long): Result<String, DbError> = Err(DbError.NotFound(id))
    }

    @Test
    fun `logError logs a lookup at ERROR or at the level given for it`() {
        val sink = Recorder()
        Log.configure { LoggerConfig(listOf(ConfiguredSink(sink, allLevels))) }.assertSuccess()
        val repository = Users()
        val cache = Users()
        val id = 7L

        repository.find(id).logError(log, "id" to id) { "lookup failed" }
        cache.find(id).logError(log, level = LogLevel.DEBUG) { "not cached" }
        repository.find(id).logError(
            log,
            level = { error -> if (error is DbError.NotFound) LogLevel.INFO else LogLevel.ERROR },
        ) { "lookup failed" }
        Log.close().assertSuccess()

        assertEquals(listOf(LogLevel.ERROR, LogLevel.DEBUG, LogLevel.INFO), sink.entries.map { it.level })
        assertEquals(mapOf<String, Any?>("id" to 7L), sink.entries.first().fields)
    }

    @Test
    fun `a text entry indents its further lines and escapes its fields`() {
        val lines = mutableListOf<String>()
        val render = lineRenderer(LogFormat.TEXT)
        val sink = LogSink("text") { entry, _ ->
            lines += render(entry, Timestamp.Off)
            Ok(Unit)
        }
        Log.configure { LoggerConfig(listOf(ConfiguredSink(sink))) }.assertSuccess()

        log.w("name" to "a.txt\nb.txt", "dir" to "C:\\logs") { "skipped a file\nits name has a line break" }
        Log.close().assertSuccess()

        assertEquals(
            "WARN    Scanner - skipped a file\n    its name has a line break name=a.txt\\nb.txt dir=C:\\\\logs",
            lines.single(),
        )
    }

    @Test
    fun `a short format writes the level and the escaped message`() {
        val short = LogFormat { entry -> "${entry.level} ${entry.message.escapeControls()}" }
        Log.configure { it.copy(sinks = listOf(ConfiguredSink(StderrSink(format = short)))) }.assertSuccess()
        Log.close().assertSuccess()

        val entry = LogEntry(Instant.fromEpochSeconds(0), "Scanner", LogLevel.INFO, "one\ntwo")
        assertEquals("INFO one\\ntwo", short.render(entry))
    }

    @Test
    fun `an audit sink that waits for room loses nothing`() {
        val store = mutableListOf<String>()
        val audit = LogSink("audit", capacity = 1, drop = DropPolicy.Wait(max = 200.milliseconds)) { entry, _ ->
            store += entry.message
            Ok(Unit)
        }
        Log.configure { LoggerConfig(listOf(ConfiguredSink(audit))) }.assertSuccess()

        repeat(1_000) { log.i { "entry $it" } }

        assertEquals(Ok(Unit), Log.close())
        assertEquals(List(1_000) { "entry $it" }, store)
    }
}
