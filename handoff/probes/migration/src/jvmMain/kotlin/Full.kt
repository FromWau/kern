import com.fromwau.kern.logger.*
import com.fromwau.kern.logger.file.FileSink
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.*
import java.io.File
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTimedValue

object Full {
    @JvmStatic fun main(a: Array<String>) {
        Log.configure { LoggerConfig(listOf(ConfiguredSink(FileSink(Path("full.log"))))) }.onError { println(it) }
        val log = Log.tag("t"); val tops = HashMap<String, Int>(); tops["warm"] = 0
        fun count(m: String) = File("full.log").let { if (it.exists()) Regex("- $m\\b").findAll(it.readText()).count() else 0 }
        log.i { "warm" }; Log.flush().onError { println(it) }
        for (free in listOf(0, 1_000, 10_000, 100_000, 1_000_000)) {
            var threw = 0; var top: Throwable? = null; var hog: Array<Any?>? = null; var spare: ByteArray? = ByteArray(free); val msg = "free$free"; val m = { msg }
            try { while (true) hog = arrayOf(hog, ByteArray(100_000)) } catch (e: OutOfMemoryError) {}
            try { while (true) hog = arrayOf(hog, ByteArray(16)) } catch (e: OutOfMemoryError) {}
            spare = null
            for (i in 0 until 50) try { Log.log("t", LogLevel.INFO, message = m) } catch (e: Throwable) { threw++; top = e }
            hog = null
            val f = Log.flush(); println("$msg: threw=$threw written=${count(msg)} flush=$f top=${top?.stackTrace?.take(2)}")
        }
        var calls = 0; var threw = 0; val tr = HashSet<String>()
        fun deep(n: Int) { try { deep(n + 1) } catch (e: StackOverflowError) {}; if (calls < 2000) { calls++; try { log.i { "deep" } } catch (e: Throwable) { threw++; tr += e.stackTrace.first().toString() } } }
        deep(0); println("deep: calls=$calls threw=$threw flush=${Log.flush()} written=${count("deep")} $tr")
        repeat(100) { log.i { "after" } }; println("${Log.close()} after=${count("after")}")
        val hang = Logger(); hang.configure { LoggerConfig(listOf(ConfiguredSink(LogSink("hang") { _, _ -> Thread.sleep(60_000); Ok(Unit) }))) }.onError { }
        hang.tag("t").i { "x" }; println(measureTimedValue { hang.close(2.seconds) }); println(measureTimedValue { hang.flush(1.seconds) })
    }
}
