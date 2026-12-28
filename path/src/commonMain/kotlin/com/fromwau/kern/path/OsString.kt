package com.fromwau.kern.path

import com.fromwau.kern.text.InternalKernApi
import com.fromwau.kern.text.decodeUtf8
import com.fromwau.kern.text.wellFormed

/**
 * A name as the system holds it: its bytes on POSIX hosts, the WTF-8 of its UTF-16 on Windows hosts, so a name that
 * is not valid text survives the trip from the system and back. One read from a byte stream, such as a record, holds
 * the bytes as written, which on Windows may not be WTF-8 and so name no file there.
 *
 * [toString] is for people and replaces what is not text; [toStringOrNull] gives the exact text or null.
 */
public class OsString internal constructor(internal val units: ByteArray) : Comparable<OsString> {
    /** This name as text, or null when it is not valid Unicode: bytes outside UTF-8, or a lone surrogate. */
    public fun toStringOrNull(): String? = units.exactTextOrNull()

    /** This name as text for people, each part that is not text shown as one U+FFFD. */
    override fun toString(): String = lossy(hostFlavour)

    public fun isEmpty(): Boolean = units.isEmpty()

    /**
     * A copy of this name's units: the system's bytes on POSIX hosts, WTF-8 on Windows hosts, or for a name read from
     * a byte stream, the bytes as written.
     */
    public fun encodedBytes(): ByteArray = units.copyOf()

    public operator fun plus(other: OsString): OsString = concat(other, hostFlavour)

    public operator fun plus(text: String): OsString = plus(OsString(text))

    override fun equals(other: Any?): Boolean = other is OsString && units.contentEquals(other.units)

    override fun hashCode(): Int = units.contentHashCode()

    /** Orders by units, each read unsigned, so on POSIX hosts names sort as the C `strcmp` sorts them. */
    override fun compareTo(other: OsString): Int {
        for (index in 0 until minOf(units.size, other.units.size)) {
            val order = units[index].toUByte().compareTo(other.units[index].toUByte())
            if (order != 0) return order
        }
        return units.size.compareTo(other.units.size)
    }

    public companion object {
        /**
         * The name these units spell, as [encodedBytes] gives them, or null on a Windows host when they are not
         * well-formed WTF-8. On a POSIX host any bytes are a name.
         */
        public fun fromEncodedBytesOrNull(bytes: ByteArray): OsString? = osStringOrNull(bytes, hostFlavour)
    }
}

/** The name spelled by [text], each lone surrogate kept, so two different strings are never one name. */
public fun OsString(text: String): OsString = OsString(text.toUnits())

/** The units a system call gave, copied and taken as they are. */
@InternalKernApi
public fun OsString.Companion.fromSystemBytes(bytes: ByteArray): OsString = OsString(bytes.copyOf())

/**
 * This name with a backslash, each character that does not show and each byte that is not text escaped, one to one, as
 * Rust's `Debug` shows an `OsStr`. So two different names never print alike, and none can start a line of its own or
 * reach a terminal as an escape sequence: `caf\xE9`, `two\nlines`, `\u{1b}[31m`.
 */
public fun OsString.toEscapedString(): String = escaped(hostFlavour)

/** A name with units of its own, so a caller never shares a path's. */
internal fun OsString.copy(): OsString = OsString(units.copyOf())

internal fun osStringOrNull(
    bytes: ByteArray,
    flavour: Flavour,
): OsString? = when {
    bytes.isRefusedAsNotWtf8(flavour) -> null
    else -> OsString(bytes.copyOf())
}

internal fun OsString.lossy(flavour: Flavour): String = when (flavour) {
    Flavour.Posix -> units.decodeUtf8(keepsSurrogates = false)
    Flavour.Windows -> units.wtf8ToUtf16().wellFormed()
}

/** On Windows a trailing lead surrogate and a leading trail surrogate join into one character, as Rust's do. */
internal fun OsString.concat(
    other: OsString,
    flavour: Flavour,
): OsString {
    val lead = units.trailingLeadSurrogateOrNull()
    val trail = other.units.leadingTrailSurrogateOrNull()
    if (flavour == Flavour.Posix || lead == null || trail == null) return OsString(units + other.units)
    val pair = charArrayOf(lead, trail).concatToString().toUnits()
    val before = units.copyOfRange(0, units.size - SURROGATE_SIZE)
    val after = other.units.copyOfRange(SURROGATE_SIZE, other.units.size)
    return OsString(before + pair + after)
}

/**
 * Valid text as it is but a backslash as `\\` and what does not show as `\n` or `\u{1b}`, each byte outside UTF-8 as
 * `\xHH`, and on Windows each surrogate as `\u{hhhh}`, one to one as Rust's `Debug` escapes them, so two different
 * names never print alike.
 */
internal fun OsString.escaped(flavour: Flavour): String =
    units.escapedBytes(surrogatesAsCodePoints = flavour == Flavour.Windows)
