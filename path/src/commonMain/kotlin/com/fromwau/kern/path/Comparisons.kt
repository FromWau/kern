package com.fromwau.kern.path

/** Rust's `Ord` for `Path`: component by component, a shorter path first when it is a prefix of the other. */
internal fun compareComponents(
    left: List<Component>,
    right: List<Component>,
): Int {
    for (index in 0 until minOf(left.size, right.size)) {
        val order = compareComponent(left[index], right[index])
        if (order != 0) return order
    }
    return left.size.compareTo(right.size)
}

/** Rust's derived order: `Prefix`, `RootDir`, `CurDir`, `ParentDir`, `Normal`, names by unsigned units. */
private fun compareComponent(
    left: Component,
    right: Component,
): Int = when {
    left is Component.Prefix && right is Component.Prefix -> comparePrefix(left.prefix, right.prefix)
    left is Component.Normal && right is Component.Normal -> left.name.compareTo(right.name)
    else -> left.rank().compareTo(right.rank())
}

private fun Component.rank(): Int = when (this) {
    is Component.Prefix -> 0
    Component.Root -> 1
    Component.CurrentDir -> 2
    Component.ParentDir -> 3
    is Component.Normal -> 4
}

/** Rust's derived order of `Prefix`: by kind first, then field by field. */
private fun comparePrefix(
    left: WindowsPrefix,
    right: WindowsPrefix,
): Int = when {
    left is WindowsPrefix.Verbatim && right is WindowsPrefix.Verbatim -> left.name.compareTo(right.name)
    left is WindowsPrefix.VerbatimUnc && right is WindowsPrefix.VerbatimUnc ->
        compareShares(left.server, left.share, right.server, right.share)
    left is WindowsPrefix.VerbatimDisk && right is WindowsPrefix.VerbatimDisk -> left.letter.compareTo(right.letter)
    left is WindowsPrefix.DeviceNs && right is WindowsPrefix.DeviceNs -> left.name.compareTo(right.name)
    left is WindowsPrefix.Unc && right is WindowsPrefix.Unc ->
        compareShares(left.server, left.share, right.server, right.share)
    left is WindowsPrefix.Disk && right is WindowsPrefix.Disk -> left.letter.compareTo(right.letter)
    else -> left.rank().compareTo(right.rank())
}

private fun compareShares(
    leftServer: OsString,
    leftShare: OsString,
    rightServer: OsString,
    rightShare: OsString,
): Int = leftServer.compareTo(rightServer).takeIf { it != 0 } ?: leftShare.compareTo(rightShare)

private fun WindowsPrefix.rank(): Int = when (this) {
    is WindowsPrefix.Verbatim -> 0
    is WindowsPrefix.VerbatimUnc -> 1
    is WindowsPrefix.VerbatimDisk -> 2
    is WindowsPrefix.DeviceNs -> 3
    is WindowsPrefix.Unc -> 4
    is WindowsPrefix.Disk -> 5
}

/** Rust's `iter_after`: how many leading components of [this] match [base], or null when [base] is not a prefix. */
internal fun List<Component>.matchedCountOrNull(base: List<Component>): Int? =
    if (base.size <= size && base.indices.all { this[it] == base[it] }) base.size else null

/**
 * Where Rust's `Components::as_path` starts after the first [matched] components: right after a prefix, as it is
 * written, or at the next component, separators and dots skipped.
 */
internal fun ParsedPath.restStart(
    matched: Int,
    unitCount: Int,
): Int = when {
    matched == 0 -> 0
    components[matched - 1] is Component.Prefix -> prefixLength
    matched < components.size -> ends[matched] - components[matched].width()
    else -> unitCount
}

/** Where Rust's `Components::as_path` ends: after the last component, trailing separators and dots dropped. */
internal fun ParsedPath.restEnd(): Int = if (components.isEmpty()) 0 else ends.last()

/** How many units a component after the first one takes. */
private fun Component.width(): Int = when (this) {
    is Component.Normal -> name.units.size
    Component.ParentDir -> 2
    Component.CurrentDir -> 1
    is Component.Prefix, Component.Root -> 0
}

/** Rust's `normalize_lexically`, rebuilt from the components so a name is never parsed again: null above the start. */
internal fun ParsedPath.normalizedUnitsOrNull(
    units: ByteArray,
    flavour: Flavour,
): ByteArray? {
    val separator = flavour.separator.code.toByte()
    // An implicit root, as of `\\server\share`, is the one unit the result holds beyond the path.
    val out = ByteArray(units.size + 1)
    var length = 0
    fun append(
        from: ByteArray,
        start: Int,
        end: Int,
    ) {
        from.copyInto(out, length, start, end)
        length += end - start
    }

    val rootComponents = when (components.firstOrNull()) {
        null -> return ByteArray(0)
        Component.ParentDir -> return null
        is Component.Normal -> 0
        Component.Root -> 1.also { out[length++] = separator }
        Component.CurrentDir -> 1.also { out[length++] = '.'.code.toByte() }
        is Component.Prefix -> {
            append(units, 0, prefixLength)
            if (components.getOrNull(1) != Component.Root) 1 else 2.also { out[length++] = separator }
        }
    }
    val root = length
    val bareDrive = prefix is WindowsPrefix.Disk && root == prefixLength
    val pushedAt = IntArray(components.size)
    var depth = 0
    for (component in components.subList(rootComponents, components.size)) {
        when (component) {
            Component.CurrentDir, Component.Root, is Component.Prefix -> {}
            Component.ParentDir -> if (length == root) return null else length = pushedAt[--depth]
            is Component.Normal -> {
                pushedAt[depth++] = length
                val needsSeparator = length > 0 && !isSeparator(out[length - 1], flavour, verbatim)
                if (needsSeparator && !(bareDrive && length == root)) out[length++] = separator
                append(component.name.units, 0, component.name.units.size)
            }
        }
    }
    return out.copyOf(length)
}
