package com.fromwau.kern.text

// The longest array every platform allocates: the JVM refuses a few bytes short of Int.MAX_VALUE.
private const val MOST_BYTES = Int.MAX_VALUE - 8

private const val LF = '\n'.code.toByte()
private const val CR = '\r'.code.toByte()

/** What [LinesAndRecords] found for the next line or record: [T] is a line's text or a record's bytes. */
internal sealed interface Split<out T> {
    data class Piece<out T>(val value: T) : Split<T>

    /** No whole piece is held yet: add more bytes, or finish at the end of the input. */
    data object Incomplete : Split<Nothing>

    /** The next piece holds more than [limitBytes]: at least [atLeastBytes], not counting its end. Nothing is taken. */
    data class TooLong(val limitBytes: Int, val atLeastBytes: Long) : Split<Nothing>
}

/**
 * Splits bytes into lines as they arrive: a line ends at `\n` or `\r\n`, both left out, and a lone `\r` stays in the
 * line. A `\n` never occurs inside a UTF-8 character, so each line decodes on its own. For
 * [ChunkedLinesAndRecords.records] it splits at any byte instead, keeping each record's bytes as they came, with or
 * without its separator.
 *
 * @property mostBytes the most bytes it holds, near the most one array can hold; a test lowers it.
 */
@InternalKernApi
public class LinesAndRecords(public val mostBytes: Int = MOST_BYTES) {
    private var held = ByteArray(0)
    private var start = 0
    private var end = 0

    // Bytes from start up to here hold no searchedFor, so a long line is not searched again with each piece.
    private var searched = 0
    private var searchedFor = LF

    /** Whether any byte is held that no line or [take] has handed out yet. */
    public val isEmpty: Boolean get() = start == end

    /** How many bytes are held. */
    public val heldBytes: Int get() = end - start

    /**
     * Holds the first [count] bytes of [bytes] after those already held. Returns false, holding nothing more, when
     * that would be more than one array can hold: a longer line can never be handed out.
     */
    public fun add(bytes: ByteArray, count: Int): Boolean {
        if (count <= 0) return true
        val kept = end - start
        if (count > mostBytes - kept) return false
        if (end + count > held.size) {
            val doubled = minOf(held.size.toLong() * 2, mostBytes.toLong()).toInt()
            val grown = if (kept + count > held.size) held.copyOf(maxOf(doubled, kept + count)) else held
            held.copyInto(grown, 0, start, end)
            held = grown
            searched -= start
            end = kept
            start = 0
        }
        bytes.copyInto(held, end, 0, count)
        end += count
        return true
    }

    /**
     * The next whole line, decoded by [decodeUtf8]'s rule, or why there is none yet. With [maxLineBytes], a longer line
     * is [Split.TooLong].
     */
    internal fun nextLine(maxLineBytes: Int? = null): Split<String> = split(LF, CR, maxLineBytes) { from, to ->
        held.decodeUtf8(from, to)
    }

    /**
     * At the end of the input: what is held as its last line, which ended without `\n`, or null when nothing is held.
     * A lone `\r` at its end stays, as anywhere else in a line.
     */
    internal fun finishLine(maxLineBytes: Int? = null): Split<String>? = finish(maxLineBytes) { from, to ->
        held.decodeUtf8(from, to)
    }

    /** The next whole record up to [separator], which ends it with [keepSeparator], or why there is none yet. */
    internal fun nextRecord(
        separator: Byte,
        maxRecordBytes: Int?,
        keepSeparator: Boolean,
    ): Split<ByteArray> = split(separator, null, maxRecordBytes) { from, to ->
        held.copyOfRange(from, if (keepSeparator) to + 1 else to)
    }

    internal fun finishRecord(maxRecordBytes: Int?): Split<ByteArray>? = finish(maxRecordBytes) { from, to ->
        held.copyOfRange(from, to)
    }

    /**
     * The held bytes up to the next [separator], which is taken and left out of [maxBytes] and of what [cut] is given,
     * as is a [dropped] byte right before it; or why there is none yet. A [dropped] byte last of all does not count
     * toward [maxBytes]: it may yet be dropped. With no [dropped] byte the [separator] sits at `to`, for a [cut] that
     * keeps it.
     */
    private inline fun <T> split(
        separator: Byte,
        dropped: Byte?,
        maxBytes: Int?,
        cut: (from: Int, to: Int) -> T,
    ): Split<T> {
        if (searchedFor != separator) {
            searchedFor = separator
            searched = start
        }
        var index = maxOf(searched, start)
        while (index < end && held[index] != separator) index++
        searched = index
        if (index == end) {
            val length = end - start - if (dropped != null && end > start && held[end - 1] == dropped) 1 else 0
            return if (maxBytes != null && length > maxBytes) {
                Split.TooLong(maxBytes, length.toLong())
            } else {
                Split.Incomplete
            }
        }
        val contentEnd = if (dropped != null && index > start && held[index - 1] == dropped) index - 1 else index
        val length = contentEnd - start
        if (maxBytes != null && length > maxBytes) return Split.TooLong(maxBytes, length.toLong())
        val piece = cut(start, contentEnd)
        start = index + 1
        searched = start
        return Split.Piece(piece)
    }

    /** At the end of the input: everything held, which ended without a separator, or null when nothing is held. */
    private inline fun <T> finish(
        maxBytes: Int?,
        cut: (from: Int, to: Int) -> T,
    ): Split<T>? {
        if (isEmpty) return null
        val length = end - start
        if (maxBytes != null && length > maxBytes) return Split.TooLong(maxBytes, length.toLong())
        val piece = cut(start, end)
        start = end
        searched = end
        return Split.Piece(piece)
    }

    /** Moves up to `buffer.size` held bytes into [buffer], as they arrived. Returns how many. */
    public fun take(buffer: ByteArray): Int {
        val count = minOf(buffer.size, end - start)
        held.copyInto(buffer, 0, start, start + count)
        start += count
        if (searched < start) searched = start
        return count
    }
}
