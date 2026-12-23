import com.fromwau.kern.logger.*
import com.fromwau.kern.logger.file.FileSink
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.*
import kotlin.time.TimeSource
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.*

/** Average cost of one call by the way the job fields get in; capacity large enough that nothing drops. */
@OptIn(DelicateCoroutinesApi::class, ExperimentalCoroutinesApi::class)
fun bench(path: String) {
    val total = 192_000
    for (round in 1..3) for (threads in listOf(1, 4, 16)) for (style in listOf("none", "call", "fields", "shared", "off")) {
        val logger = Logger()
        val sink: LogSink = FileSink(Path("$path-$round-$threads-$style.log"), format = LogFormat.JSON, capacity = 400_000)
        val level = if (style == "off") LogLevel.WARN else LogLevel.INFO
        logger.configure { LoggerConfig(listOf(ConfiguredSink(sink, SinkConfig(level)))) }.onError { println(it) }
        val tagged = logger.tag("ingest.parser")
        val shared = tagged.fields { mapOf("job" to "j", "worker" to 1) }
        val pool = newFixedThreadPoolContext(threads, "bench")
        val start = TimeSource.Monotonic.markNow()
        runBlocking {
            repeat(threads) { worker ->
                launch(pool) {
                    repeat(total / threads) { n ->
                        when (style) {
                            "none", "off" -> tagged.i { "handled a job of some ordinary length" }
                            "call" -> tagged.i("job" to "j", "worker" to worker, "n" to n) { "handled a job of some ordinary length" }
                            "fields" -> tagged.forJob("j", worker).i("n" to n) { "handled a job of some ordinary length" }
                            else -> shared.i("n" to n) { "handled a job of some ordinary length" }
                        }
                    }
                }
            }
        }
        val took = start.elapsedNow()
        pool.close()
        val closing = TimeSource.Monotonic.markNow()
        val closed = logger.close(20.seconds)
        if (round > 1) println("threads=$threads $style perCallNs=${took.inWholeNanoseconds * threads / total} drain=${closing.elapsedNow()} ${if (closed.isError()) closed.toString() else ""}")
    }
}
