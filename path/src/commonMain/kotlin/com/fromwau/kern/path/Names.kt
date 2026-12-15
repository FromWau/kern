package com.fromwau.kern.path

/** Rust's `file_name`: the last component when it is a name. */
internal fun ParsedPath.lastName(): OsString? = (components.lastOrNull() as? Component.Normal)?.name

/** Rust's `parent`: where the path before the last component ends, when that component is a name, `.` or `..`. */
internal fun ParsedPath.parentEndOrNull(): Int? = when (components.lastOrNull()) {
    null, is Component.Prefix, Component.Root -> null
    else -> if (components.size == 1) 0 else ends[components.size - 2]
}

/** Rust's `file_stem` of [name]: the part before its last dot, all of it when there is none or the only dot leads. */
internal fun stemOf(name: OsString): OsString =
    name.lastDotOrNull()?.let { OsString(name.units.copyOfRange(0, it)) } ?: name

/** Rust's `extension` of [name]: the part after its last dot, null when there is none or the only dot leads. */
internal fun extensionOf(name: OsString): OsString? =
    name.lastDotOrNull()?.let { OsString(name.units.copyOfRange(it + 1, name.units.size)) }

/** Where Rust's `rsplit_file_at_dot` splits; a last dot at index 0, as in `.bashrc`, splits nothing. */
private fun OsString.lastDotOrNull(): Int? = units.lastIndexOf('.'.code.toByte()).takeIf { it > 0 }
