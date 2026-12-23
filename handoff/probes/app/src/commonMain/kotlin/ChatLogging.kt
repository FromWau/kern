import com.fromwau.kern.logger.*
import com.fromwau.kern.result.*
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

enum class Build { DEBUG, RELEASE }

interface CrashReporting {
    fun start(): LogSink
    fun stop() {}
}

class ChatLogging(val logger: Logger, private val crashes: CrashReporting, val screen: DebugLogSink = DebugLogSink()) {
    private val log = logger.tag("Logging")
    private var remote: LogSink? = null
    val crashReporting: Boolean get() = remote != null

    fun setUp(build: Build, consent: Boolean): Result<Unit, ConfigError> {
        val console = if (build == Build.DEBUG) LogLevel.VERBOSE else LogLevel.WARN
        return logger.configure {
            LoggerConfig(listOf(
                ConfiguredSink(PlatformSink(), SinkConfig(level = console)),
                ConfiguredSink(screen, SinkConfig(level = LogLevel.DEBUG)),
            ))
        }.onSuccess { if (build == Build.RELEASE && consent) grantConsent() }
    }
    fun grantConsent() {
        if (crashReporting) return
        val sink = crashes.start()
        logger.configure { it.copy(sinks = it.sinks + ConfiguredSink(sink, SinkConfig(level = LogLevel.ERROR), ::redact)) }
            .onSuccess { remote = sink }.onError { log.w(it) { "no crash reporting" } }
    }
    suspend fun revokeConsent(timeout: Duration = 2.seconds): Result<Flushed, FlushError> {
        val gone = remote
        logger.configure { c -> c.copy(sinks = c.sinks.filterNot { it.sink === gone }) }
            .onSuccess { remote = null }.onError { log.w(it) { "still crash reporting" } }
        return logger.awaitFlushed(timeout).also { crashes.stop() }
    }
    suspend fun onBackground(timeout: Duration = 5.seconds): Boolean = logger.awaitFlushed(timeout) == Ok(Flushed.FullyWritten)
}
