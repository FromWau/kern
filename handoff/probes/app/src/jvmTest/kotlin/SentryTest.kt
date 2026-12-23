import com.fromwau.kern.logger.*
import com.fromwau.kern.logger.sentry.SentrySink
import com.fromwau.kern.result.*
import io.sentry.SentryEvent
import io.sentry.kotlin.multiplatform.Sentry
import kotlinx.coroutines.runBlocking
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.*

class SentryTest {
    private val events = CopyOnWriteArrayList<SentryEvent>()
    private fun init() = Sentry.initWithPlatformOptions { o ->
        o.dsn = "https://key@127.0.0.1/1"
        o.setBeforeSend { e, _ -> events += e; null }
    }
    private fun Logger.show(t: String) = println("PROBE $t")
    @Test fun masked() = runBlocking<Unit> {
        val logger = Logger(); val logging = ChatLogging(logger, SentryReporting(::init))
        logging.setUp(Build.RELEASE, consent = true)
        val log = logger.tag("Login")
        log.e(IllegalStateException("bad ${personal("meet at noon")}"), "phone" to personal("+491701234567")) { "failed" }
        log.e(LoginError.Locked("+491701234567")) { "locked" }
        println("FLUSH " + logger.awaitFlushed())
        for (e in events) println("SENTRY ${e.exceptions?.map { "${it.type}: ${it.value} ${it.stacktrace?.frames?.size}" }} msg=${e.message?.formatted} tags=${e.tags} extras=${e.extras} fp=${e.fingerprints}")
        assertFalse(events.any { "noon" in it.toString() })
        println("recipe finds it: ${logger.sinks.value.any { it.sink is SentrySink }}")
        logging.revokeConsent(); log.e { "after" }; assertEquals(2, events.size)
        logging.grantConsent(); log.e { "again" }; logger.awaitFlushed(); assertEquals(3, events.size)
        val plain = Logger(); plain.configure { LoggerConfig(listOf(ConfiguredSink(SentrySink()))) }
        plain.tag("P").e(LoginError.Locked("+491701234567")) { "locked" }; plain.awaitFlushed()
        println("UNWRAPPED tags=${events.last().tags} fp=${events.last().fingerprints}")
        logging.revokeConsent()
    }
}
