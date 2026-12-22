package com.fromwau.kern.path

import com.fromwau.kern.text.InternalKernApi

/** Rust's `PathBuf::push`: [child] read by this path's rules, then appended or replacing this path. */
internal fun Path.pushed(child: Path): Path {
    val own = if (child.flavour == flavour) child else Path(child.units, flavour)
    val parsed = parsed()
    val childParsed = own.parsed()
    val separator = byteArrayOf(flavour.separator.code.toByte())
    return when {
        own.isAbsolute || childParsed.prefix != null -> own
        // `/` does not separate after `\\?\`, so the child is pushed component by component.
        parsed.verbatim && own.units.isNotEmpty() -> Path(verbatimJoinedUnits(childParsed), flavour)
        childParsed.hasRoot -> Path(units.copyOfRange(0, parsed.prefixLength) + own.units, flavour)
        needsSeparator(parsed) -> Path(units + separator + own.units, flavour)
        else -> Path(units + own.units, flavour)
    }
}

/**
 * The entry [name] in this folder: `div` for a name taken from a path, a listing or a link, which stays a name where
 * `div` would read it as a drive that replaces this path, so `x` with `c:` is `x\c:`, and `""` with `c:` is `.\c:`.
 * In a `\\?\` folder, where `/` does not separate, `a/..` stays one name too.
 */
@InternalKernApi
public fun Path.entry(name: OsString): Path {
    val child = Path(name, flavour)
    val separator = flavour.separator.code.toByte()
    val verbatim = parsed().verbatim
    val isVerbatimName = verbatim && child.units.isNotEmpty() && !child.isDotName()
    return when {
        !child.startsOutside() && !isVerbatimName -> pushed(child)
        units.isEmpty() -> child.keptBelow()
        needsSeparator(parsed(), verbatim) -> Path(units + separator + child.units, flavour)
        else -> Path(units + child.units, flavour)
    }
}

/** This path, which starts with a name, behind `.\` when that name alone would be read as a drive or a root. */
internal fun Path.keptBelow(): Path =
    if (startsOutside()) Path(".".toUnits() + flavour.separator.code.toByte() + units, flavour) else this

/** This path, which starts at a root, with one separator there instead of several, which may start a network path. */
internal fun Path.withOneLeadingSeparator(): Path {
    val afterRoot = units.indexOfFirst { !isSeparator(it, flavour, verbatim = false) }
    val start = if (afterRoot < 0) units.size else afterRoot
    return Path(units.copyOfRange(start - 1, units.size), flavour)
}

/** Whether this path is spelled `.` or `..`, which step to a folder and are no name. */
private fun Path.isDotName(): Boolean = units.contentEquals(".".toUnits()) || units.contentEquals("..".toUnits())

/** Whether this path starts at a prefix or a root, and so replaces what it is joined to, or part of it. */
private fun Path.startsOutside(): Boolean = !startsInWorkingDirectory

/** This path up to the end of its name, any separator and `.` after it cut off; as it is when it has no name. */
@InternalKernApi
public fun Path.endingAtName(): Path {
    val parsed = parsed()
    return if (parsed.lastName() == null) this else Path(units.copyOfRange(0, parsed.restEnd()), flavour)
}

/** Rust's `set_extension`: the name cut after its stem, then `.` and [extension] unless that is empty. */
internal fun Path.extensionReplaced(extension: OsString): Path {
    val parsed = parsed()
    val name = parsed.lastName() ?: return this
    val stemEnd = parsed.ends.last() - name.units.size + stemOf(name).units.size
    val stem = units.copyOfRange(0, stemEnd)
    if (extension.isEmpty()) return Path(stem, flavour)
    return Path(stem + '.'.code.toByte() + extension.units, flavour)
}

/** Whether a relative child needs a separator first: not after nothing, a separator, or a bare drive `C:`. */
private fun Path.needsSeparator(
    parsed: ParsedPath,
    verbatim: Boolean = false,
): Boolean = units.isNotEmpty() &&
    !isSeparator(units.last(), flavour, verbatim) &&
    !(parsed.prefix is WindowsPrefix.Disk && parsed.prefixLength == units.size)

/** This verbatim path's components, then [child]'s: `.` dropped, `..` taking a last name, a root back to the prefix. */
private fun Path.verbatimJoinedUnits(child: ParsedPath): ByteArray {
    val parsed = parsed()
    val components = parsed.components.toMutableList()
    for (component in child.components) {
        when (component) {
            Component.Root -> {
                components.subList(1, components.size).clear()
                components += component
            }
            Component.CurrentDir -> Unit
            Component.ParentDir -> {
                if (components.last() is Component.Normal) components.removeAt(components.lastIndex)
            }
            is Component.Normal, is Component.Prefix -> components += component
        }
    }
    var joined = units.copyOfRange(0, parsed.prefixLength)
    var previous = components.first()
    for (component in components.drop(1)) {
        if (component != Component.Root && previous != Component.Root) joined += '\\'.code.toByte()
        joined += component.verbatimUnits()
        previous = component
    }
    return joined
}

private fun Component.verbatimUnits(): ByteArray = when (this) {
    Component.Root -> "\\".toUnits()
    Component.CurrentDir -> ".".toUnits()
    Component.ParentDir -> "..".toUnits()
    is Component.Normal -> name.units
    is Component.Prefix -> ByteArray(0)
}
