import com.fromwau.kern.logger.*
import com.fromwau.kern.logger.sentry.SentrySink
import io.sentry.ScopeType
import io.sentry.kotlin.multiplatform.Sentry

class SentryReporting(private val init: () -> Unit) : CrashReporting {
    override fun start(): LogSink { init(); return SentrySink() }
    override fun stop() {
        SentrySink.clearBreadcrumbs()
        io.sentry.Sentry.configureScope(ScopeType.GLOBAL) { it.user = null }
        Sentry.close()
    }
}
