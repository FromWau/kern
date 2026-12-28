@file:OptIn(ExperimentalWasmJsInterop::class, InternalKernApi::class)

package com.fromwau.kern.logger

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.host.isNode
import com.fromwau.kern.result.Ok
import com.fromwau.kern.terminal.Stream
import com.fromwau.kern.terminal.WriteError
import com.fromwau.kern.text.InternalKernApi
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.js

@JsName("console")
private external object JsConsole {
    fun debug(message: String)
    fun info(message: String)
    fun warn(message: String)
    fun error(message: String)
}

/**
 * The console method of each severity, so a browser's devtools filter by level. Lines are never coloured: a
 * browser console shows ANSI codes as text.
 */
internal actual fun platformWriter(): EntryWriter {
    val render = lineRenderer(LogFormat.TEXT)
    val isNode = isNode()
    return EntryWriter { entry, config ->
        val line = render(entry, config.timestamp)
        when (entry.level) {
            LogLevel.VERBOSE, LogLevel.DEBUG -> JsConsole.debug(line)
            LogLevel.INFO -> JsConsole.info(line)
            LogLevel.WARN -> JsConsole.warn(line)
            LogLevel.ERROR, LogLevel.WTF, LogLevel.OFF -> JsConsole.error(line)
        }
        if (isNode) {
            val stream = if (entry.level.reaches(LogLevel.WARN)) Stream.Err else Stream.Out
            currentWriter?.givenToNode(entry, stream) { answer ->
                askNode(stdout = stream == Stream.Out) { code, errno ->
                    answer(code?.let { writeError(stream, it, errno) })
                }
            }
        }
        Ok(Unit)
    }
}

/** The error that Node.js names [code], with the system's own number [errno], or 0 for none. */
private fun writeError(stream: Stream, code: String, errno: Int): WriteError = when {
    code == "EPIPE" -> WriteError.BrokenPipe(stream)
    errno != 0 -> WriteError.Refused(stream, SystemCause.ofErrnoName(code), errno)
    else -> WriteError.Unknown(stream)
}

// Node.js answers the writes of a stream in their order, and a failed one fails all that wait behind it. So an empty
// write right after a line of the console, whose own answer the console keeps, ends as that line does. One per line, as
// a stream forgets a failure once it has told of it. kern:terminal's wait would also hide errors of the app's own
// writes. Through the class of the stream, as an app that captures its output puts a function of its own on the stream
// itself, which often answers nobody.
/** Calls [answer] once what was written to the stream has left the program or failed; false where it cannot say. */
private fun askNode(stdout: Boolean, answer: (code: String?, errno: Int) -> Unit): Boolean = js(
    """(() => {
        try {
            const stream = stdout ? process.stdout : process.stderr;
            Object.getPrototypeOf(stream).write.call(stream, '', error => {
                if (error == null) return answer(null, 0);
                // As the console does: without a listener the error event that follows would end the program.
                const isEmitted = stream._writableState && stream._writableState.errorEmitted;
                if (!isEmitted && stream.listenerCount('error') === 0) stream.once('error', () => {});
                answer(String(error.code || ''), typeof error.errno === 'number' ? -error.errno : 0);
            });
            return true;
        } catch (e) {
            return false;
        }
    })()""",
)

internal actual fun writeToStandardError(text: String) {
    JsConsole.error(text)
}
