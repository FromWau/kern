import com.fromwau.kern.logger.*
import com.fromwau.kern.result.*
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

sealed interface CollectorError : ResultError { data object Offline : CollectorError }
fun interface CollectorApi { suspend fun post(batch: List<LogEntry>): EmptyResult<CollectorError> }

fun collectorSink(api: CollectorApi, capacity: Int = 500, batch: Int = 50, gather: Duration = 1.seconds,
                  timeout: Duration = 15.seconds, backoff: Duration = 10.seconds): LogSink =
    SuspendingSink("collector", onFailure = SinkFailure.Retry(backoff), capacity = capacity, batch = batch,
        gather = gather, timeout = timeout) { entries, _ -> api.post(entries).mapError { SinkError.Dropped(it) } }
