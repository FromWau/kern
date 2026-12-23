import com.fromwau.kern.logger.*
import com.fromwau.kern.result.*
import kotlin.time.*

// Stands for the wanted overload: the same name beside the block form.
class Two { fun fields(vararg f: Pair<String, Any?>) = "values"; fun fields(block: () -> Map<String, Any?>) = "block" }

fun main() {
    val two = Two()
    println("fields(pair): ${two.fields("job" to 7)}, fields { map }: ${two.fields { mapOf("job" to 7) }}, fields(): ${two.fields()}")
    val _ = Log.configure { LoggerConfig(listOf(ConfiguredSink(LogSink("noop", capacity = 300_000) { _, _ -> Ok(Unit) }))) }
    val plain = Log.tag("bench")
    val bound = mapOf("job" to 7, "worker" to 1)
    val block = plain.fields { bound }
    fun run(call: () -> Unit): Long { val m = TimeSource.Monotonic.markNow(); repeat(200_000) { call() }; val t = m.elapsedNow().inWholeNanoseconds / 200_000; val _ = Log.flush(); return t }
    repeat(5) { println("ns per call: in the call ${run { plain.i("job" to 7, "worker" to 1) { "done" } }}, block ${run { block.i { "done" } }}, none ${run { plain.i { "done" } }}") }
}
