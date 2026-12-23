import com.fromwau.kern.logger.*
import com.fromwau.kern.result.*
import org.slf4j.LoggerFactory
import org.slf4j.MDC
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread

/** Many threads use SLF4J and Log first at the same moment; then a hook logs through SLF4J while Log closes. */
object FirstUse {
    @JvmStatic fun main(a: Array<String>) {
        val go = CountDownLatch(1)
        val ts = List(16) { i -> thread { go.await(); MDC.put("requestId", "r$i"); if (i % 2 == 0) LoggerFactory.getLogger("lib.$i").info("first") else Log.tag("own.$i").i { "first" } } }
        go.countDown(); ts.forEach { it.join() }
        Runtime.getRuntime().addShutdownHook(Thread { LoggerFactory.getLogger("lib.hook").info("in hook"); println(Log.close()) })
        repeat(4) { i -> thread(isDaemon = true) { while (true) { LoggerFactory.getLogger("lib.bg").debug("x"); Thread.sleep(1) } } }
    }
}
