package com.fromwau.kern.fs.coroutines

/**
 * The type of the file system that holds [path], an absolute path with its links resolved, as [mountInfo], the text of
 * `/proc/self/mountinfo`, lists it: the one mounted at the longest mount point that is [path] or one of its folders,
 * the last listed where several are mounted on the same point. Null where no line holds it.
 */
internal fun mountedTypeAt(mountInfo: String, path: String): String? {
    var type: String? = null
    var longest = -1
    for (line in mountInfo.lineSequence()) {
        // Fields per proc(5): id, parent, major:minor, root, mount point, options, optional fields, "-", type, ...
        val fields = line.split(' ')
        val separator = fields.withIndex().indexOfFirst { (index, field) -> index >= 6 && field == "-" }
        if (separator < 0 || separator + 1 >= fields.size) continue
        val mountPoint = fields[4].unescapeOctal()
        if (mountPoint.length >= longest && path.isAtOrBelow(mountPoint)) {
            type = fields[separator + 1].unescapeOctal()
            longest = mountPoint.length
        }
    }
    return type
}

private fun String.isAtOrBelow(folder: String): Boolean =
    this == folder || folder == "/" || startsWith("$folder/")

private val octalEscape = Regex("""\\([0-7]{3})""")

/** The kernel writes a space, tab, newline or backslash in a mount point as `\` and three octal digits. */
private fun String.unescapeOctal(): String =
    octalEscape.replace(this) { it.groupValues[1].toInt(8).toChar().toString() }
