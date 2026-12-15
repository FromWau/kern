package com.fromwau.kern.path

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
private fun Path.needsSeparator(parsed: ParsedPath): Boolean = units.isNotEmpty() &&
    !isSeparator(units.last(), flavour, verbatim = false) &&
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
