package com.fromwau.kern.fs.coroutines

import com.fromwau.kern.path.Path
import com.fromwau.kern.path.encodedBytes
import java.io.ByteArrayOutputStream

/**
 * The type of the file system that holds [path], an absolute path with its links resolved, as [mountInfo], the bytes of
 * `/proc/self/mountinfo`, lists it: the one mounted at the longest mount point that is [path] or one of its folders,
 * the last listed where several are mounted on the same point. Null where no line holds it.
 */
internal fun mountedTypeAt(mountInfo: ByteArray, path: Path): String? {
    val target = path.encodedBytes()
    var type: String? = null
    var longest = -1
    for (line in mountInfo.splitAt(NEWLINE)) {
        // Fields per proc(5): id, parent, major:minor, root, mount point, options, optional fields, "-", type, ...
        val fields = line.splitAt(SPACE)
        val separator = fields.withIndex().indexOfFirst { (val index, val field = value) ->
            index >= 6 && field.contentEquals(DASH)
        }
        if (separator < 0 || separator + 1 >= fields.size) continue
        val mountPoint = fields[4].unescapeOctal()
        if (mountPoint.size >= longest && target.isAtOrBelow(mountPoint)) {
            type = fields[separator + 1].unescapeOctal().decodeToString()
            longest = mountPoint.size
        }
    }
    return type
}

private const val NEWLINE = '\n'.code.toByte()
private const val SPACE = ' '.code.toByte()
private const val SLASH = '/'.code.toByte()
private const val BACKSLASH = '\\'.code.toByte()
private val DASH = byteArrayOf('-'.code.toByte())

private fun ByteArray.splitAt(separator: Byte): List<ByteArray> {
    val parts = mutableListOf<ByteArray>()
    var start = 0
    for (at in indices) {
        if (this[at] == separator) {
            parts += copyOfRange(start, at)
            start = at + 1
        }
    }
    parts += copyOfRange(start, size)
    return parts
}

private fun ByteArray.isAtOrBelow(folder: ByteArray): Boolean = when {
    contentEquals(folder) || folder.contentEquals(byteArrayOf(SLASH)) -> true
    size <= folder.size || this[folder.size] != SLASH -> false
    else -> copyOfRange(0, folder.size).contentEquals(folder)
}

/** The kernel writes a space, tab, newline or backslash in a mount point as `\` and three octal digits. */
private fun ByteArray.unescapeOctal(): ByteArray {
    val bytes = ByteArrayOutputStream(size)
    var at = 0
    while (at < size) {
        val escaped = this[at] == BACKSLASH && at + 3 < size && (1..3).all { this[at + it].isOctalDigit() }
        if (escaped) {
            bytes.write((1..3).fold(0) { value, offset -> value * 8 + (this[at + offset] - '0'.code.toByte()) })
            at += 4
        } else {
            bytes.write(this[at].toInt())
            at += 1
        }
    }
    return bytes.toByteArray()
}

private fun Byte.isOctalDigit(): Boolean = this in '0'.code.toByte()..'7'.code.toByte()
