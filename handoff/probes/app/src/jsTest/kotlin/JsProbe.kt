import com.fromwau.kern.logger.*
import com.fromwau.kern.result.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest
import kotlin.js.Promise
import kotlin.test.*
import kotlin.time.Duration.Companion.milliseconds

class JsProbe {
    @Test fun whenDoesTheSendStart() = runTest { withContext(Dispatchers.Default) {
        var calls = 0
        val l = Logger(); l.configure { LoggerConfig(listOf(ConfiguredSink(SuspendingSink("r") { _, _ -> calls++; Ok(Unit) }))) }
        l.tag("a").e { "x" }
        val before = calls; val f = l.flush(); val at = calls
        var micro = -1; Promise.resolve(Unit).then { micro = calls }
        delay(50)
        println("PROBE2 js before=$before at flush return=$at in next microtask=$micro later=$calls $f")
    } }
    private fun deep(f: () -> Unit) { try { deep(f) } catch (e: Throwable) { f(); throw e } }
    @Test fun fullStack() = runTest { withContext(Dispatchers.Default) {
        repeat(15) { round ->
        val got = mutableListOf<String>()
        val l = Logger(); l.configure { LoggerConfig(listOf(ConfiguredSink(LogSink("r") { e, _ -> got += e.tag + ":" + e.message.take(60); Ok(Unit) }))) }
        var threw = 0; var calls = 0
        try { deep { if (calls < 200) { val id = ++calls; try { l.tag("a").e { "deep$id" } } catch (e: Throwable) { threw++ } } } } catch (e: Throwable) {}
        val f = l.awaitFlushed(); l.tag("a").e { "after" }; l.awaitFlushed()
        val kern = got.filter { it.startsWith("kern") }; val own = got.filter { it.startsWith("a:deep") }
        println("PROBE2 round=$round calls=$calls threw=$threw first=$f own=${own.size} distinct=${own.distinct().size} msgThrew=${got.count { "message threw" in it }} kern=${kern.size} $kern")
        } } }
}
