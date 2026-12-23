import com.fromwau.kern.logger.*
import com.fromwau.kern.result.*

private const val OPEN = '\u2068'
private const val CLOSE = '\u2069'

/** Marks personal text wherever it goes: a message, a field, an exception message. */
fun personal(value: Any?): String = "$OPEN$value$CLOSE"

private val marked = Regex("$OPEN[^$CLOSE]*$CLOSE?")
private val phone = Regex("""\+?\d[\d ()/-]{6,}\d""")

fun redact(text: String): String = text.replace(marked, "<redacted>").replace(phone, "<phone>")

/** An error with personal data in it says how it reads without. Keeps its class, so Sentry still groups by it. */
interface Personal { fun masked(): ResultError }
data class RedactedError(val text: String) : ResultError {
    override fun toString() = text
}

class RedactedThrowable(type: String, text: String?, cause: Throwable?) : Exception("$type: $text", cause)

expect fun copyFrames(from: Throwable, to: Throwable)

fun redact(t: Throwable, depth: Int = 0): Throwable =
    RedactedThrowable(
        t::class.simpleName ?: "Throwable",
        runCatching { t.message }.getOrNull()?.let(::redact),
        t.cause?.takeIf { depth < 5 }?.let { redact(it, depth + 1) },
    ).also { copyFrames(t, it) }

fun redact(value: Any?): Any? = when (value) {
    null, is Boolean, is Int, is Double, is Float, is Short, is Byte -> value
    else -> redact(value.toString())
}

fun redact(entry: LogEntry): LogEntry = entry.copy(
    message = redact(entry.message),
    fields = entry.fields.mapValues { redact(it.value) },
    throwable = entry.throwable?.let { redact(it) },
    error = entry.error?.let { e ->
        val safe = (e as? Personal)?.masked() ?: e
        if (redact(safe.toString()) == safe.toString()) safe else RedactedError(redact(safe.toString()))
    },
)

