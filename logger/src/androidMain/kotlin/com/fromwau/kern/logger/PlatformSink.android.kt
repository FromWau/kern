package com.fromwau.kern.logger

import com.fromwau.kern.result.Ok
import android.util.Log as Logcat

/**
 * What logcat keeps of an entry for its tag and text: LOGGER_ENTRY_MAX_PAYLOAD, 4068 bytes on every Android, less the
 * priority's byte and the zero byte that ends each of the two.
 */
private const val TAG_AND_TEXT_BYTES = 4_065

/** What a piece holds even after a tag that leaves no room, so a long text never becomes an entry per character. */
private const val MIN_TEXT_BYTES = 100

/**
 * Logcat carries the tag, severity and timestamp itself, so it is given the message, fields and error rather than
 * a rendered line.
 */
internal actual fun platformWriter(): EntryWriter = EntryWriter { entry, _ ->
    val message = entry.summary()
    try {
        write(entry.level, entry.tag, message, entry.throwable)
    } catch (e: Throwable) {
        // Logcat renders the trace unguarded: a throwable whose toString() throws would fail every attempt.
        reportRenderingThrew("$THROWABLE_SUBJECT: Logcat could not write it", e)
        write(entry.level, entry.tag, entry.body(), throwable = null)
    }
    Ok(Unit)
}

private fun write(level: LogLevel, tag: String, message: String, throwable: Throwable?) {
    // Log splits a long text only in its calls that take a throwable, and by characters, where the limit is in bytes.
    val maxBytes = maxOf(TAG_AND_TEXT_BYTES - tag.byteCount(), MIN_TEXT_BYTES)
    writeInPieces(message.withStackTrace(throwable), maxBytes) { writePiece(level, tag, it) }
}

private fun writePiece(level: LogLevel, tag: String, text: String) {
    when (level) {
        LogLevel.VERBOSE -> Logcat.v(tag, text)
        LogLevel.DEBUG -> Logcat.d(tag, text)
        LogLevel.INFO -> Logcat.i(tag, text)
        LogLevel.WARN -> Logcat.w(tag, text)
        LogLevel.ERROR -> Logcat.e(tag, text)
        // Log.wtf may end the process under some system settings, which a logger must never do.
        LogLevel.WTF, LogLevel.OFF -> Logcat.println(Logcat.ASSERT, tag, text)
    }
}

private fun String.withStackTrace(throwable: Throwable?): String =
    if (throwable == null) this else "$this\n${Logcat.getStackTraceString(throwable)}"
