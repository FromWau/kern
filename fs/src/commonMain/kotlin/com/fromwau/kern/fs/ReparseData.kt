package com.fromwau.kern.fs

/**
 * The target that the first [length] bytes of a Windows symlink's or junction's reparse data name: the substitute
 * name, as stored when relative and in its Win32 spelling otherwise. Null for any other kind of reparse point, or data
 * too short for its names. Plain byte arithmetic, so it is tested on every target although only Windows native reads
 * such data.
 */
internal fun linkTargetOf(
    data: ByteArray,
    length: Int,
): String? {
    if (length < REPARSE_HEADER_BYTES) return null
    val tag = LinkTag.fromOrNull(data.uIntAt(0)) ?: return null
    if (length < tag.pathsStart) return null
    // The path Windows follows, as Rust, Go, CPython and .NET read it; the print name is for display and can differ.
    val start = tag.pathsStart + data.uShortAt(ReparseField.SubstituteNameOffset.at)
    val bytes = data.uShortAt(ReparseField.SubstituteNameLength.at)
    if (start + bytes > length) return null
    val substitute = CharArray(bytes / 2) { data.uShortAt(start + it * 2).toChar() }.concatToString()
    val relative = tag == LinkTag.Symlink && data.uIntAt(ReparseField.SymlinkFlags.at) and SYMLINK_FLAG_RELATIVE != 0u
    return if (relative) substitute else inWin32Spelling(substitute)
}

/**
 * The Win32 spelling of the NT path [nt]: `\??\C:\x` reads `C:\x`, `\??\UNC\server\share` reads `\\server\share`, any
 * other `\??\x` reads `\\?\x`, and a path without the `\??\` prefix is kept as is.
 */
private fun inWin32Spelling(nt: String): String {
    if (!nt.startsWith(NT_PREFIX)) return nt
    val rest = nt.removePrefix(NT_PREFIX)
    return when {
        rest.startsWith(NT_UNC_FOLDER) -> "\\\\" + rest.removePrefix(NT_UNC_FOLDER)
        rest.length >= 2 && rest[1] == ':' -> rest
        else -> VERBATIM_PREFIX + rest
    }
}

/** Whether the reparse [data] is a junction's. */
internal fun isJunctionData(data: ByteArray): Boolean =
    data.size >= REPARSE_HEADER_BYTES && data.uIntAt(0) == LinkTag.MountPoint.value

private fun ByteArray.uShortAt(index: Int): Int =
    (this[index].toInt() and 0xFF) or ((this[index + 1].toInt() and 0xFF) shl 8)

private fun ByteArray.uIntAt(index: Int): UInt = (uShortAt(index) or (uShortAt(index + 2) shl 16)).toUInt()

/** The reparse tags that name a link target, each with where its names start: a symlink has four bytes of flags. */
private enum class LinkTag(val value: UInt, val pathsStart: Int) {
    /** IO_REPARSE_TAG_SYMLINK. */
    Symlink(0xA000_000Cu, 20),

    /** IO_REPARSE_TAG_MOUNT_POINT, a junction. */
    MountPoint(0xA000_0003u, 16),
    ;

    companion object {
        fun fromOrNull(value: UInt): LinkTag? = entries.firstOrNull { it.value == value }
    }
}

/**
 * Where each field read here sits in a REPARSE_DATA_BUFFER: after the tag and two lengths come the substitute name's
 * offset and length, the print name's, and a symlink's flags.
 */
private enum class ReparseField(val at: Int) {
    SubstituteNameOffset(8),
    SubstituteNameLength(10),
    SymlinkFlags(16),
}

// The tag, two lengths and both names' offsets and lengths, which every link's data holds.
private const val REPARSE_HEADER_BYTES = 16

/** SYMLINK_FLAG_RELATIVE. */
private const val SYMLINK_FLAG_RELATIVE = 1u

private const val NT_PREFIX = "\\??\\"
private const val NT_UNC_FOLDER = "UNC\\"
