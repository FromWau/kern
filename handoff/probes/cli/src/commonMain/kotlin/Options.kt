package sift

import com.fromwau.kern.logger.LogLevel
import com.fromwau.kern.result.*

sealed interface UsageError : ResultError {
    data class UnknownFlag(val flag: String) : UsageError
    data class MissingValue(val flag: String) : UsageError
    data class BadLogOnly(val raw: String) : UsageError
    data class ExtraArgument(val raw: String) : UsageError
    data object NoFolder : UsageError
}

fun UsageError.words(): String = when (this) {
    is UsageError.UnknownFlag -> "unknown option $flag"
    is UsageError.MissingValue -> "$flag needs a value"
    is UsageError.BadLogOnly -> "--log-only takes NAME=LEVEL, such as sift.walk=debug, not $raw"
    is UsageError.ExtraArgument -> "only one folder, please: $raw"
    UsageError.NoFolder -> "which folder? usage: sift [-q|-v|-vv] [--log-file FILE] [--log-only NAME=LEVEL] DIR"
}

/** What could be read, with the first error: a bad flag must still reach the log file. */
data class Options(
    val dir: String? = null,
    val level: LogLevel = LogLevel.INFO,
    val logFile: String? = null,
    val only: Map<String, LogLevel> = emptyMap(),
    val crash: Boolean = false,
    val error: UsageError? = null,
)

fun parse(args: List<String>): Options {
    var options = Options()
    fun fail(error: UsageError) {
        if (options.error == null) options = options.copy(error = error)
    }
    val rest = ArrayDeque(args)
    while (rest.isNotEmpty()) {
        when (val arg = rest.removeFirst()) {
            "-q" -> options = options.copy(level = LogLevel.ERROR)
            "-v" -> options = options.copy(level = LogLevel.DEBUG)
            "-vv" -> options = options.copy(level = LogLevel.VERBOSE)
            "--crash" -> options = options.copy(crash = true)
            "--log-file" -> rest.removeFirstOrNull()?.let { options = options.copy(logFile = it) }
                ?: fail(UsageError.MissingValue(arg))
            "--log-only" -> {
                val raw = rest.removeFirstOrNull()
                val level = raw?.substringAfter('=', "")
                    ?.let { name -> LogLevel.entries.firstOrNull { it.name.equals(name, ignoreCase = true) } }
                when {
                    raw == null -> fail(UsageError.MissingValue(arg))
                    level == null -> fail(UsageError.BadLogOnly(raw))
                    else -> options = options.copy(only = options.only + (raw.substringBefore('=') to level))
                }
            }
            else -> when {
                arg.startsWith("-") -> fail(UsageError.UnknownFlag(arg))
                options.dir != null -> fail(UsageError.ExtraArgument(arg))
                else -> options = options.copy(dir = arg)
            }
        }
    }
    if (options.dir == null) fail(UsageError.NoFolder)
    return options
}
