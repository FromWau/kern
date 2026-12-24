package com.fromwau.kern.logger.slf4j

import com.fromwau.kern.logger.Log
import com.fromwau.kern.logger.LogLevel
import kotlin.time.Instant
import org.slf4j.Marker
import org.slf4j.event.Level
import org.slf4j.event.LoggingEvent
import org.slf4j.event.SubstituteLoggingEvent
import org.slf4j.helpers.LegacyAbstractLogger
import org.slf4j.helpers.MessageFormatter
import org.slf4j.helpers.NormalizedParameters
import org.slf4j.spi.LoggingEventAware

/** Sends what is logged under [name] to the global `Log`, with the name as the tag. */
internal class KernLogger(name: String) : LegacyAbstractLogger(), LoggingEventAware {
    // SLF4J loggers are serializable: reading one back asks SLF4J for the logger of its name.
    @Transient
    private val tagged = Log.tag(name)

    init {
        this.name = name
    }

    override fun isTraceEnabled(): Boolean = tagged.takes(LogLevel.VERBOSE)

    override fun isDebugEnabled(): Boolean = tagged.takes(LogLevel.DEBUG)

    override fun isInfoEnabled(): Boolean = tagged.takes(LogLevel.INFO)

    override fun isWarnEnabled(): Boolean = tagged.takes(LogLevel.WARN)

    override fun isErrorEnabled(): Boolean = tagged.takes(LogLevel.ERROR)

    override fun getFullyQualifiedCallerName(): String? = null

    override fun handleNormalizedLoggingCall(
        level: Level,
        marker: Marker?,
        messagePattern: String?,
        arguments: Array<out Any?>?,
        throwable: Throwable?,
    ) {
        // SLF4J leaves a throwable that is the only argument among the arguments.
        val call = NormalizedParameters.normalize(messagePattern, arguments, throwable)
        Log.log(name, level.toKern(), call.throwable, fields = CallFields(listOfNotNull(marker))) {
            messageOf(call.message, call.arguments)
        }
    }

    /** Takes what the fluent API logs, and what other threads logged while SLF4J was starting. */
    override fun log(event: LoggingEvent) {
        val call = NormalizedParameters.normalize(event)
        val markers = event.markers.orEmpty().filterNotNull()
        val pairs = event.keyValuePairs.orEmpty()
        val fields = if (event is SubstituteLoggingEvent) {
            // SLF4J replays such an event on a thread that did not log it.
            CallFields(markers, pairs, hasOwnMdc = false, threadName = event::getThreadName)
        } else {
            CallFields(markers, pairs)
        }
        val at = event.timeStamp.takeIf { it > 0 }?.let(Instant::fromEpochMilliseconds)
        Log.log(name, event.level.toKern(), call.throwable, fields = fields, at = at) {
            messageOf(call.message, call.arguments)
        }
    }
}

private fun messageOf(pattern: String?, arguments: Array<out Any?>?): String =
    MessageFormatter.basicArrayFormat(pattern, arguments) ?: "null"

private fun Level.toKern(): LogLevel = when (this) {
    Level.TRACE -> LogLevel.VERBOSE
    Level.DEBUG -> LogLevel.DEBUG
    Level.INFO -> LogLevel.INFO
    Level.WARN -> LogLevel.WARN
    Level.ERROR -> LogLevel.ERROR
}
