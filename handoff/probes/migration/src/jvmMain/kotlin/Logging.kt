import com.fromwau.kern.logger.*
import com.fromwau.kern.logger.file.FileSink
import com.fromwau.kern.logger.file.Rolling
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.*
import com.fromwau.kern.terminal.escapeControls
import org.slf4j.MDC
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.time.Duration.Companion.seconds
import kotlin.time.toJavaInstant

private val shortTime = DateTimeFormatter.ofPattern("HH:mm:ss.SSS").withZone(ZoneId.systemDefault())
private val fullTime = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss,SSS").withZone(ZoneId.systemDefault())

private fun LogEntry.level() = (if (level == LogLevel.VERBOSE) "TRACE" else level.name).padEnd(5)
private fun LogEntry.field(name: String) = fields[name]?.toString().orEmpty().escapeControls()
private fun LogEntry.body() = message.escapeControls() + error?.let { " error=$it".escapeControls() }.orEmpty() +
    throwable?.let { "\n" + it.stackTraceToString().trimEnd().escapeControls(keepLayout = true).prependIndent("    ") }.orEmpty()

/** Logback's %logger{36}. */
fun abbreviate(name: String, target: Int): String {
    var trim = name.length - target
    val parts = name.split('.')
    return parts.withIndex().joinToString(".") { (val i = index, val part = value) ->
        if (i == parts.lastIndex || trim <= 0 || part.isEmpty()) part else part.take(1).also { trim -= part.length - 1 }
    }
}

val consoleFormat = LogFormat { e ->
    "${shortTime.format(e.timestamp.toJavaInstant())} [${e.field("thread")}] ${e.level()} ${abbreviate(e.tag, 36).escapeControls()} [${e.field("requestId")}] - ${e.body()}"
}
val fileFormat = LogFormat { e ->
    "${fullTime.format(e.timestamp.toJavaInstant())} ${e.level()} [${e.field("thread")}] ${e.tag.escapeControls()} [${e.field("requestId")} ${e.field("user")}] - ${e.body()}"
}
val auditFormat = LogFormat { e -> "${fullTime.format(e.timestamp.toJavaInstant())} ${e.message.escapeControls()}" }

fun config(levels: Map<String, LogLevel>, console: LogSink, file: LogSink, audit: LogSink): LoggerConfig {
    val app = SinkConfig(LogLevel.INFO, tags = levels + ("audit" to LogLevel.OFF))
    return LoggerConfig(listOf(
        ConfiguredSink(console, app),
        ConfiguredSink(file, app),
        ConfiguredSink(audit, SinkConfig(LogLevel.OFF, tags = mapOf("audit" to LogLevel.INFO))),
    ))
}

object Logging {
    private val wait = DropPolicy.Wait(10.seconds)
    private val console = StdoutSink(format = consoleFormat, drop = wait)
    private val file = FileSink(Path("logs/orders.log"), format = fileFormat, drop = wait, rolling = Rolling(maxBytes = 10_000_000, keep = 99))
    private val audit = FileSink(Path("logs/audit.log"), format = auditFormat, drop = wait)

    fun levels(levels: Map<String, LogLevel>) =
        Log.configure { config(levels, console, file, audit) }.onError { System.err.println("keeping the old levels: $it") }

    fun close() = Log.close(20.seconds).onError { System.err.println("log lines lost: ${it.errors}") }
}

fun TaggedLogger.withContext() = fields { MDC.getCopyOfContextMap().orEmpty() + ("thread" to Thread.currentThread().name) }
