import com.fromwau.kern.logger.*
import com.fromwau.kern.logger.file.*
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.*
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.*

expect fun onCrash(block: (Throwable) -> Unit)

fun TaggedLogger.forJob(job: String, worker: Int): TaggedLogger {
    val bound = mapOf("job" to job, "worker" to worker)
    return fields { bound }
}

class ServiceLog(
    val logger: Logger,
    path: Path,
    capacity: Int = 10_000,
    drop: DropPolicy = DropPolicy.Wait(1.seconds),
    rolling: Rolling? = null,
) {
    val console = StderrSink()
    val file = FileSink(path, format = LogFormat.JSON, capacity = capacity, drop = drop, rolling = rolling)

    fun install(): Result<Unit, ConfigError> = logger.configure {
        LoggerConfig(listOf(ConfiguredSink(console, SinkConfig(LogLevel.WARN)), ConfiguredSink(file)))
    }

    private fun change(change: (SinkConfig) -> SinkConfig): Result<Unit, ConfigError> = logger.configure { config ->
        config.copy(sinks = config.sinks.map { if (it.sink === file) it.copy(config = change(it.config)) else it })
    }

    suspend fun debugComponent(tag: String, duration: Duration): Result<Unit, ConfigError> {
        change { it.copy(tags = it.tags + (tag to LogLevel.DEBUG)) }.onError { return Err(it) }
        delay(duration)
        return change { it.copy(tags = it.tags - tag) }
    }

    fun shutdown() {
        logger.close(5.seconds).onError { failed -> println("log entries lost: ${failed.errors}") }
    }
}
