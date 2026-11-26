package com.fromwau.kern.text

// The longest array every platform allocates: the JVM refuses a few bytes short of Int.MAX_VALUE.
private const val MOST_BYTES = Int.MAX_VALUE - 8

private const val LF = '\n'.code.toByte()
private const val CR = '\r'.code.toByte()

/** What [Lines.next] found in the bytes it holds. */
@InternalKernApi
public sealed interface NextLine {
    /** A whole line, without its `\n` or `\r\n`, decoded by [decodeUtf8]'s rule. */
    public data class Line(val text: String) : NextLine

    /** No whole line is held yet: add more bytes, or [Lines.finish] at the end of the input. */
    public data object Incomplete : NextLine

    /**
     * The next line holds more than [limitBytes]: at least [atLeastBytes], not counting its ending. Nothing is taken.
     */
    public data class TooLong(
        val limitBytes: Int,
        val atLeastBytes: Long,
    ) : NextLine
}

/**
 * Splits bytes into lines as they arrive: a line ends at `\n` or `\r\n`, both left out, and a lone `\r` stays in the
 * line. A `\n` never occurs inside a UTF-8 character, so each line decodes on its own.
 *
 * @property mostBytes the most bytes it holds, near the most one array can hold; a test lowers it.
 */
@InternalKernApi
public class Lines(public val mostBytes: Int = MOST_BYTES) {
    private var held = ByteArray(0)
    private var start = 0
    private var end = 0

    // Bytes from start up to here hold no LF, so a long line is not searched again with each piece.
    private var searched = 0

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

    /** The next whole line, or why there is none yet. With [maxLineBytes], a longer line is [NextLine.TooLong]. */
    public fun next(maxLineBytes: Int? = null): NextLine {
        var index = maxOf(searched, start)
        while (index < end && held[index] != LF) index++
        searched = index
        if (index == end) {
            // A CR at the end may be the first half of a CRLF, so it does not count yet.
            val length = end - start - if (end > start && held[end - 1] == CR) 1 else 0
            return if (maxLineBytes != null && length > maxLineBytes) {
                NextLine.TooLong(maxLineBytes, length.toLong())
            } else {
                NextLine.Incomplete
            }
        }
        val contentEnd = if (index > start && held[index - 1] == CR) index - 1 else index
        val length = contentEnd - start
        if (maxLineBytes != null && length > maxLineBytes) return NextLine.TooLong(maxLineBytes, length.toLong())
        val text = held.decodeUtf8(start, contentEnd)
        start = index + 1
        searched = start
        return NextLine.Line(text)
    }

    /**
     * At the end of the input: what is held as its last line, which ended without `\n`, or null when nothing is held.
     * A lone `\r` at its end stays, as anywhere else in a line.
     */
    public fun finish(maxLineBytes: Int? = null): NextLine? {
        if (isEmpty) return null
        val length = end - start
        if (maxLineBytes != null && length > maxLineBytes) return NextLine.TooLong(maxLineBytes, length.toLong())
        val text = held.decodeUtf8(start, end)
        start = end
        searched = end
        return NextLine.Line(text)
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
