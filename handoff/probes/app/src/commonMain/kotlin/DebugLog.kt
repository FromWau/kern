import com.fromwau.kern.logger.*
import com.fromwau.kern.result.*
import kotlinx.coroutines.flow.*

data class LogFilter(val tag: String? = null, val level: LogLevel = LogLevel.VERBOSE)

class DebugLogSink(private val keep: Int = 200) : LogSink {
    override val name = "debug-screen"
    private val recent = MutableStateFlow<List<LogEntry>>(emptyList())

    override fun write(entry: LogEntry, config: SinkConfig): EmptyResult<SinkError> {
        recent.update { (it + entry).takeLast(keep) }
        return Ok(Unit)
    }

    fun entries(filter: Flow<LogFilter>): Flow<List<LogEntry>> = combine(recent, filter) { all, f ->
        all.filter { it.level >= f.level && (f.tag == null || it.tag == f.tag) }
    }
}
