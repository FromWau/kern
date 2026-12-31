import com.fromwau.kern.logger.*
import com.fromwau.kern.result.*
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.LockSupport
import kotlin.time.Duration.Companion.seconds

class Counting : LogSink {
    val written = AtomicLong()
    override val name = "counting"
    override val capacity = 200_000
    override fun write(entry: LogEntry, config: SinkConfig): EmptyResult<SinkError> { written.lazySet(written.get() + 1); return Ok(Unit) }
}

fun main() {
    val sink = Counting(); val logger = Logger()
    logger.configure { LoggerConfig(listOf(ConfiguredSink(sink))) }.onError { error("$it") }
    val log = logger.tag("bench"); var sent = 0L
    fun disabled(n: Int): Double { val t = System.nanoTime(); for (i in 0 until n) log.d { "x$i" }; return (System.nanoTime() - t).toDouble() / n }
    // The call alone, to a sink whose worker sleeps: it is given time to fall asleep in between.
    fun idle(n: Int): Double { var sum = 0L; for (i in 0 until n) { val t = System.nanoTime(); log.i { "line" }; sum += System.nanoTime() - t; sent++
        while (sink.written.get() < sent) Thread.onSpinWait(); LockSupport.parkNanos(20_000) }; return sum.toDouble() / n }
    // From the call to the write.
    fun trip(n: Int): Double { val t = System.nanoTime(); for (i in 0 until n) { log.i { "line" }; sent++; while (sink.written.get() < sent) Thread.onSpinWait() }; return (System.nanoTime() - t).toDouble() / n }
    fun burst(n: Int): Pair<Double, Double> { val t = System.nanoTime(); for (i in 0 until n) log.i { "line" }; val c = System.nanoTime(); logger.flush(30.seconds).onError { error("$it") }; val e = System.nanoTime(); sent += n
        return (c - t).toDouble() / n to (e - t).toDouble() / n }
    repeat(3) { disabled(3_000_000); idle(4_000); trip(40_000); repeat(6) { burst(100_000) } }
    val bursts = List(12) { burst(100_000) }
    println("disabled ${disabled(20_000_000)} idle ${idle(8_000)} trip ${trip(60_000)} call ${bursts.map { it.first }.sorted()[6]} drain ${bursts.map { it.second }.sorted()[6]}")
    logger.close(5.seconds); System.exit(0)
}
