import com.fromwau.kern.logger.*
import com.fromwau.kern.result.*
import kotlinx.coroutines.*
import kotlin.time.*

// Threads of their own, as many as asked for, each logging the same number of entries into a sink that does nothing.
@OptIn(DelicateCoroutinesApi::class, ExperimentalCoroutinesApi::class)
fun main(args: Array<String>) {
    val threads = args[0].toInt()
    val capacity = args[1].toInt()
    val each = 200_000 / threads
    val sink = LogSink("noop", capacity = capacity) { _, _ -> Ok(Unit) }
    val _ = Log.configure { LoggerConfig(listOf(ConfiguredSink(sink))) }
    val log = Log.tag("bench")
    val pools = List(threads) { newSingleThreadContext("t$it") }
    val out = StringBuilder()
    repeat(4) {
        val spent = runBlocking {
            pools.map { pool ->
                async(pool) {
                    val start = TimeSource.Monotonic.markNow()
                    repeat(each) { n -> log.i("job" to n, "worker" to 1) { "done" } }
                    start.elapsedNow()
                }
            }.awaitAll()
        }
        out.append(" ").append((spent.sumOf { it.inWholeNanoseconds } / (each.toLong() * threads)))
        val _ = Log.flush()
    }
    println("threads=$threads capacity=$capacity ns per call:$out")
}
