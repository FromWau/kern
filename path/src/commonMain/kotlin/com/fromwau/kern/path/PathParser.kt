package com.fromwau.kern.path

/** How many leading units Rust reads, `/` as `\`, to tell a Windows prefix. */
private const val PREFIX_HEAD_SIZE = 8

/**
 * A path split as Rust's `Components` splits it. [ends] holds, per component, the unit index just past it, so the
 * path up to component `i` is `units[0 until ends[i]]`, as Rust's `Components::as_path` gives it.
 */
internal class ParsedPath(
    val components: List<Component>,
    val ends: IntArray,
    val prefix: WindowsPrefix?,
    val prefixLength: Int,
    val hasRoot: Boolean,
    val verbatim: Boolean,
)

internal fun parse(
    units: ByteArray,
    flavour: Flavour,
): ParsedPath {
    val prefix = if (flavour == Flavour.Windows) units.windowsPrefixOrNull() else null
    val prefixLength = prefix?.length() ?: 0
    val verbatim = prefix.isVerbatim()
    // Rust tells the physical root with both Windows separators, even after a verbatim prefix.
    val hasPhysicalRoot = units.size > prefixLength && isSeparator(units[prefixLength], flavour, verbatim = false)
    val hasRoot = hasPhysicalRoot || prefix.hasImplicitRoot()
    val includesCurrentDir = !hasRoot && units.startsWithCurrentDir(prefixLength, flavour, verbatim)

    val components = mutableListOf<Component>()
    val ends = mutableListOf<Int>()
    fun add(
        component: Component,
        end: Int,
    ) {
        components += component
        ends += end
    }

    var position = prefixLength
    if (prefix != null) {
        // Rust's as_path keeps a `.` after a bare drive (`C:.` of `C:./a`), though the components drop it.
        add(Component.Prefix(prefix), if (includesCurrentDir) prefixLength + 1 else prefixLength)
    }
    when {
        hasPhysicalRoot -> add(Component.Root, ++position)
        prefix != null -> if (prefix.hasImplicitRoot() && !verbatim) add(Component.Root, prefixLength)
        includesCurrentDir -> add(Component.CurrentDir, ++position)
    }
    while (position < units.size) {
        var end = position
        while (end < units.size && !isSeparator(units[end], flavour, verbatim)) end++
        units.componentOrNull(position, end, verbatim)?.let { add(it, end) }
        position = end + 1
    }
    return ParsedPath(components, ends.toIntArray(), prefix, prefixLength, hasRoot, verbatim)
}

/** Whether [unit] separates components: `/` on POSIX, `\` and `/` on Windows, only `\` after `\\?\`. */
internal fun isSeparator(
    unit: Byte,
    flavour: Flavour,
    verbatim: Boolean,
): Boolean = when (flavour) {
    Flavour.Posix -> unit.isChar('/')
    Flavour.Windows -> unit.isChar('\\') || !verbatim && unit.isChar('/')
}

private fun Byte.isChar(char: Char): Boolean = this == char.code.toByte()

private fun ByteArray.startsWithCurrentDir(
    start: Int,
    flavour: Flavour,
    verbatim: Boolean,
): Boolean = start < size && this[start].isChar('.') &&
    (start + 1 == size || isSeparator(this[start + 1], flavour, verbatim))

/** Rust's `parse_single_component`: null for an empty part and for `.`, except that a verbatim path keeps `.`. */
private fun ByteArray.componentOrNull(
    start: Int,
    end: Int,
    verbatim: Boolean,
): Component? {
    val length = end - start
    return when {
        length == 0 -> null
        length == 1 && this[start].isChar('.') -> if (verbatim) Component.CurrentDir else null
        length == 2 && this[start].isChar('.') && this[start + 1].isChar('.') -> Component.ParentDir
        else -> Component.Normal(OsString(copyOfRange(start, end)))
    }
}

private fun WindowsPrefix?.isVerbatim(): Boolean =
    this is WindowsPrefix.Verbatim || this is WindowsPrefix.VerbatimDisk || this is WindowsPrefix.VerbatimUnc

private fun WindowsPrefix?.hasImplicitRoot(): Boolean = this != null && this !is WindowsPrefix.Disk

/** Rust's `Prefix::len`: how many units the prefix takes. */
private fun WindowsPrefix.length(): Int = when (this) {
    is WindowsPrefix.Disk -> 2
    is WindowsPrefix.VerbatimDisk -> 6
    is WindowsPrefix.Verbatim -> 4 + name.units.size
    is WindowsPrefix.DeviceNs -> 4 + name.units.size
    is WindowsPrefix.Unc -> 2 + server.units.size + shareLength(share)
    is WindowsPrefix.VerbatimUnc -> 8 + server.units.size + shareLength(share)
}

private fun shareLength(share: OsString): Int = if (share.isEmpty()) 0 else 1 + share.units.size

/** Rust's `parse_prefix` for Windows: `\\?\` must be written with `\`, every other prefix takes `/` as well. */
private fun ByteArray.windowsPrefixOrNull(): WindowsPrefix? {
    val head = ByteArray(minOf(PREFIX_HEAD_SIZE, size)) { if (this[it].isChar('/')) '\\'.code.toByte() else this[it] }
    fun headHas(
        index: Int,
        text: String,
    ): Boolean = index + text.length <= head.size && text.indices.all { head[index + it].isChar(text[it]) }

    if (!headHas(0, "\\\\")) return driveOrNull(0)?.let(WindowsPrefix::Disk)
    if (headHas(2, "?\\") && (0 until 4).none { this[it].isChar('/') }) {
        if (headHas(4, "UNC\\")) {
            val server = nextComponent(8, verbatim = true)
            val share = nextComponent(server.rest, verbatim = true)
            return WindowsPrefix.VerbatimUnc(server.name, share.name)
        }
        return driveExactOrNull(4)?.let(WindowsPrefix::VerbatimDisk)
            ?: WindowsPrefix.Verbatim(nextComponent(4, verbatim = true).name)
    }
    if (headHas(2, ".\\")) return WindowsPrefix.DeviceNs(nextComponent(4, verbatim = false).name)
    val server = nextComponent(2, verbatim = false)
    val share = nextComponent(server.rest, verbatim = false)
    return if (server.name.isEmpty() || share.name.isEmpty()) null else WindowsPrefix.Unc(server.name, share.name)
}

/** `C:` at [start], its letter upper-case, or null. */
private fun ByteArray.driveOrNull(start: Int): Char? {
    if (start + 1 >= size || !this[start + 1].isChar(':')) return null
    val letter = (this[start].toInt() and 0xFF).toChar()
    return if (letter in 'a'..'z' || letter in 'A'..'Z') letter.uppercaseChar() else null
}

/** A drive at [start] followed by `\` or the end, as a verbatim path needs it. */
private fun ByteArray.driveExactOrNull(start: Int): Char? =
    if (start + 2 >= size || this[start + 2].isChar('\\')) driveOrNull(start) else null

private class PrefixPart(val name: OsString, val rest: Int)

/** Rust's `parse_next_component`: the name from [start] to the next separator, and where the units after it start. */
private fun ByteArray.nextComponent(
    start: Int,
    verbatim: Boolean,
): PrefixPart {
    var end = start
    while (end < size && !isSeparator(this[end], Flavour.Windows, verbatim)) end++
    return PrefixPart(OsString(copyOfRange(start, end)), minOf(end + 1, size))
}
