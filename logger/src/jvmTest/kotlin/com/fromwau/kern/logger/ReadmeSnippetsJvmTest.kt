package com.fromwau.kern.logger

import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.ResultError
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.result.onError
import com.fromwau.kern.terminal.escapeControls
import com.fromwau.kern.terminal.yellow
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/** A program that logs to standard error, flushes and then prints to it itself. */
internal object FlushFirstProgram {
    @JvmStatic
    fun main(args: Array<String>) {
        Log.configure { LoggerConfig(listOf(ConfiguredSink(StderrSink()))) }.assertSuccess()
        val log = Log.tag("tool")
        repeat(500) { log.w("file" to it) { "skipped" } }

        Log.flush(1.seconds).onError { error -> System.err.println("log entries lost: $error") }
        System.err.println("done, with 500 files skipped")
    }
}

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
        Log.close().onError { error -> println("log entries lost: $error") }

        assertEquals(emptyList<String>(), printed)
    }

    @Test
    fun `a logger with fields adds the request to what the call passes`() {
        val sink = Recorder()
        Log.configure { LoggerConfig(listOf(ConfiguredSink(sink))) }.assertSuccess()
        val request = Request(id = "r1", user = "ada")

        val log = Log.tag("Checkout").fields("request" to request.id)

        log.i("order" to 7) { "paid" }
        Log.close().assertSuccess()

        assertEquals(listOf<Pair<String, Any?>>("request" to "r1", "order" to 7), sink.entries.single().fields.toList())
    }

    @Test
    fun `a fields block reads the session anew for every entry`() {
        val sink = Recorder()
        Log.configure { LoggerConfig(listOf(ConfiguredSink(sink))) }.assertSuccess()
        val session = Session(user = "ada", isTest = true, labels = mapOf("plan" to "free"))
        val log = Log.tag("Checkout").fields {
            "user" to session.user
            if (session.isTest) "test" to true
            putAll(session.labels)
        }

        log.i { "paid" }
        session.user = "bob"
        session.isTest = false
        log.i { "paid" }
        Log.close().assertSuccess()

        assertEquals(
            listOf<Map<String, Any?>>(
                mapOf("user" to "ada", "test" to true, "plan" to "free"),
                mapOf("user" to "bob", "plan" to "free"),
            ),
            sink.entries.map { it.fields },
        )
    }

    private class Session(var user: String, var isTest: Boolean, val labels: Map<String, String>)

    private class Request(val id: String, val user: String)

    context(request: Request)
    private fun TaggedLogger.ofRequest(): TaggedLogger =
        fields("request" to request.id, "user" to request.user)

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
        val log = Log.tag("Checkout").fields { putAll(MDC.getCopyOfContextMap().orEmpty()) }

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
        val remote = SuspendingSink("remote", onFailure = SinkFailure.Retry(atMost = 60.seconds)) { entries, _ ->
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
        Log.configure { it.copy(sinks = listOf(ConfiguredSink(StderrSink(format = short)))) }
            .onError { error -> println("keeping the old format: $error") }
        Log.close().assertSuccess()

        assertEquals(emptyList<String>(), printed)

        val entry = LogEntry(Instant.fromEpochSeconds(0), "Scanner", LogLevel.INFO, "one\ntwo")
        assertEquals("INFO one\\ntwo", short.render(entry))
    }

    @Test
    fun `a short format colours the level alone`() {
        val short = LogFormat { entry -> entry.level.style("${entry.level}") + " ${entry.message.escapeControls()}" }

        val entry = LogEntry(Instant.fromEpochSeconds(0), "Scanner", LogLevel.WARN, "one\ntwo")
        assertEquals(yellow("WARN") + " one\\ntwo", short.render(entry))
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

    private class Scanner(private val log: TaggedLogger) {
        fun scan() {
            log.i("count" to 412) { "scan complete" }
        }
    }

    @Test
    fun `a class logs to the logger its constructor is given`() {
        val sink = Recorder()
        Log.configure { LoggerConfig(listOf(ConfiguredSink(sink))) }.assertSuccess()

        Scanner(Log.tag("Scanner")).scan()
        Log.close().assertSuccess()

        val entry = sink.entries.single()
        assertEquals("Scanner", entry.tag)
        assertEquals(412, entry.fields["count"])
    }

    @Test
    fun `workers that ended before the close lose nothing`() {
        val sink = Recorder()
        Log.configure { LoggerConfig(listOf(ConfiguredSink(sink))) }.assertSuccess()
        val workers = Executors.newFixedThreadPool(4)
        repeat(100) { workers.execute { log.i { "entry $it" } } }

        workers.shutdown()
        workers.awaitTermination(10, TimeUnit.SECONDS)
        Log.close().onError { error -> println("log entries lost: $error") }

        assertEquals(emptyList<String>(), printed)
        assertEquals(100, sink.entries.size)
    }

    @Test
    fun `watching health tells of dropped entries and of a sink that fails`() = runBlocking {
        val banners = Channel<String>(Channel.UNLIMITED)
        val release = CountDownLatch(1)
        val slow = LogSink("slow", capacity = 1) { _, _ ->
            release.await()
            Ok(Unit)
        }
        val broken = LogSink("broken") { _, _ -> Err(SinkError.Dropped(UploadError.Refused)) }
        Log.configure { LoggerConfig(listOf(ConfiguredSink(slow), ConfiguredSink(broken))) }.assertSuccess()
        val scope = CoroutineScope(Dispatchers.Default)
        fun showBanner(text: String) = banners.trySend(text).getOrThrow()

        Log.sinks.value.forEach { sink ->
            scope.launch {
                var known = 0L
                sink.health.collect { health ->
                    val since = health.failingSince
                    val dropped = health.dropped
                    if (since != null) {
                        showBanner("${sink.name} has failed since $since: ${health.lastError}")
                    } else if (dropped == null) {
                        showBanner("${sink.name} lost entries, and nobody can say how many")
                    } else if (dropped > known) {
                        showBanner("${sink.name} lost ${dropped - known} entries")
                    }
                    known = dropped ?: known
                }
            }
        }
        repeat(10) { log.i { "entry $it" } }
        release.countDown()
        val _ = Log.flush()

        withTimeout(20.seconds) {
            val seen = mutableListOf<String>()
            while (seen.none { it.startsWith("slow lost ") } || seen.none { it.startsWith("broken has failed since ") }) {
                seen += banners.receive()
            }
        }
        scope.cancel()
        val _ = Log.close()
    }

    @Test
    fun `an audit tag goes to a sink of its own and to no other`() {
        val app = Recorder("app")
        val audit = Recorder("audit")

        Log.configure {
            LoggerConfig(
                listOf(
                    ConfiguredSink(app, SinkConfig(tags = mapOf("audit" to LogLevel.OFF))),
                    ConfiguredSink(audit, SinkConfig(level = LogLevel.OFF, tags = mapOf("audit" to LogLevel.INFO))),
                ),
            )
        }.onError { error -> println("keeping the old sinks: $error") }
        log.i { "scan" }
        Log.tag("audit.login").i { "ada" }
        Log.close().assertSuccess()

        assertEquals(emptyList<String>(), printed)
        assertEquals(listOf("scan"), app.entries.map { it.message })
        assertEquals(listOf("ada"), audit.entries.map { it.message })
    }

    @Test
    fun `a pattern as code writes the fields after the message`() {
        val line = LogFormat { entry ->
            val fields = entry.fields.entries.joinToString("") { (val key, val value) -> " $key=$value" }
            val error = entry.error?.let { " error=$it" }.orEmpty()
            val start = "${entry.timestamp} [${entry.level}] ${entry.tag}"
            val first = "$start: ${entry.message}$fields$error".escapeControls()
            val trace = entry.throwable?.stackTraceToString()?.trimEnd()?.escapeControls(keepLayout = true)
            if (trace == null) first else "$first\n${trace.prependIndent("    ")}"
        }

        val entry = LogEntry(Instant.fromEpochSeconds(0), "Scanner", LogLevel.INFO, "done", mapOf("count" to 3))
        assertEquals("1970-01-01T00:00:00Z [INFO] Scanner: done count=3", line.render(entry))
        val failed = entry.copy(throwable = IllegalStateException("no\n1970 forged"), error = UploadError.Refused)
        val lines = line.render(failed).lines()
        assertEquals("1970-01-01T00:00:00Z [INFO] Scanner: done count=3 error=${UploadError.Refused}", lines.first())
        assertTrue(lines.drop(1).any { "IllegalStateException: no" in it })
        assertTrue(lines.drop(1).all { it.startsWith("    ") }, "$lines")
    }

    @Test
    fun `a field holds the name of the thread that logs`() {
        val sink = Recorder()
        Log.configure { LoggerConfig(listOf(ConfiguredSink(sink))) }.assertSuccess()
        val log = Log.tag("Checkout").fields { "thread" to Thread.currentThread().name }

        thread(name = "worker-1") { log.i { "paid" } }.join()
        Log.close().assertSuccess()

        assertEquals("worker-1", sink.entries.single().fields["thread"])
    }

    @Test
    fun `text written to standard error after a flush comes after the lines logged before it`() {
        val output = outputsOf(listOf(listOf(FlushFirstProgram::class.java.name)), heap = "64m", limit = 30.seconds)
            .single()
            .orEmpty()
            .lines()
            .filter { "skipped" in it }

        assertEquals(501, output.size)
        assertEquals("done, with 500 files skipped", output.last())
    }
}
