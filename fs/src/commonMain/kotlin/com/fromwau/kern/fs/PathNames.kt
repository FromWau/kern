package com.fromwau.kern.fs

import com.fromwau.kern.path.Component
import com.fromwau.kern.path.Flavour
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.cutToPrint
import com.fromwau.kern.path.encodedBytes
import com.fromwau.kern.path.entry
import com.fromwau.kern.path.fromSystemBytes
import com.fromwau.kern.path.hostFlavour
import com.fromwau.kern.path.isRefusedAsNotWtf8
import com.fromwau.kern.path.printed
import com.fromwau.kern.text.MAX_NAME_BYTES
import com.fromwau.kern.text.OneNameProblem
import com.fromwau.kern.text.oneNameProblem

/**
 * What keeps this string from being one name in a folder, such as a file name a user typed, or null when it can be
 * one. The empty string is [NameProblem.Empty], while a name of spaces is one name, as POSIX has it. `/` is
 * [NameProblem.Separator] on every platform, and `\` on Windows only, where it separates names. Half of a surrogate
 * pair on its own is [NameProblem.UnpairedSurrogate]. A name longer than 255 bytes in UTF-8 is [NameProblem.TooLong].
 * On Windows a name that reads as a drive, such as `c:` or `c:y`, is [NameProblem.DriveRelative], since `dir / name`
 * would leave `dir`. Last, a name shaped like a copy a write leaves beside its file, such as `.notes.md.<id>.tmp`, is
 * [NameProblem.LeftoverName]. Only the string is inspected: nothing is looked up.
 *
 * ```kotlin
 * name.nameProblem()?.let { return println("not a file name: $it") }
 * val file = dir / name
 * ```
 *
 * @param staged also judges the name as the calls [MAX_STAGED_NAME_BYTES] lists take one: past it and up to 255 bytes
 *   it is [NameProblem.TooLongToStage], checked before [NameProblem.LeftoverName].
 */
public fun String.nameProblem(staged: Boolean = false): NameProblem? =
    unpairedSurrogateOrNull() ?: OsString(this).nameProblem(staged)

/**
 * What keeps this name from being one name in a folder, as [String.nameProblem] judges text, for a name as the system
 * holds it, such as one [Reader.list] gave. Its length counts its bytes as the system holds them, and it is never
 * [NameProblem.UnpairedSurrogate], since such a name is not text to begin with. On Windows, units that are not WTF-8,
 * as a record read from a byte stream may hold, are [NameProblem.NotWtf8].
 */
public fun OsString.nameProblem(staged: Boolean = false): NameProblem? = nameProblem(staged, hostFlavour)

/** [nameProblem] by the rules of [flavour]. */
internal fun OsString.nameProblem(
    staged: Boolean,
    flavour: Flavour,
): NameProblem? = plainNameProblem(flavour)
    ?: NameProblem.DriveRelative.takeIf { readsAsDrive(flavour) }
    ?: NameProblem.TooLongToStage.takeIf { staged && isTooLongToStage() }
    ?: NameProblem.LeftoverName.takeIf { isLeftoverName() }

/** Whether this one name reads as a drive under [flavour], as `c:y` does on Windows, so a join leaves the folder. */
private fun OsString.readsAsDrive(flavour: Flavour): Boolean =
    flavour == Flavour.Windows && !(Path("", flavour) / this).startsInWorkingDirectory

/** Whether this name leaves no room for the link or claim a stage makes beside it, as [MAX_STAGED_NAME_BYTES] says. */
internal fun OsString.isTooLongToStage(): Boolean = byteSize() > MAX_STAGED_NAME_BYTES

/**
 * [nameProblem] without [NameProblem.DriveRelative] and [NameProblem.LeftoverName], for a name that is looked at or
 * removed rather than made.
 */
internal fun OsString.plainNameProblem(flavour: Flavour = hostFlavour): NameProblem? {
    val units = encodedBytes()
    return when {
        NUL_UNIT in units -> NameProblem.Nul
        isRefusedAsNotWtf8(flavour) -> NameProblem.NotWtf8
        units.isEmpty() -> NameProblem.Empty
        this == CURRENT_DIR -> NameProblem.Dot
        this == PARENT_DIR -> NameProblem.DotDot
        units.any { it.isSeparator(flavour) } -> NameProblem.Separator
        units.size > MAX_NAME_BYTES -> NameProblem.TooLong
        else -> null
    }
}

/** [String.nameProblem] without [NameProblem.DriveRelative] and [NameProblem.LeftoverName]. */
internal fun String.plainNameProblem(): NameProblem? = unpairedSurrogateOrNull() ?: OsString(this).plainNameProblem()

/**
 * [NameProblem.UnpairedSurrogate] when half of a surrogate pair is the first thing keeping this text from being one
 * name; null otherwise, the other checks left to the name's units.
 */
private fun String.unpairedSurrogateOrNull(): NameProblem? =
    NameProblem.UnpairedSurrogate.takeIf { oneNameProblem() == OneNameProblem.UnpairedSurrogate }

/** Whether this unit separates names under [flavour]: `/` everywhere, `\` on Windows too. */
private fun Byte.isSeparator(flavour: Flavour = hostFlavour): Boolean =
    this == SLASH_UNIT || flavour == Flavour.Windows && this == BACKSLASH_UNIT

/**
 * What keeps this string from being a relative path that stays below the folder it is joined to, such as a path a
 * manifest names inside a package, or null when it is one. Only the string is inspected: nothing is looked up, and a
 * symlink on the way is not seen. Every [Writer] call checks the names it is given this way.
 *
 * ```kotlin
 * settings.logFile.relativePathProblem()?.let { problem ->
 *     return println("logFile must be a path inside the log folder: $problem")
 * }
 * ```
 *
 * A leading `/` is [RelativePathProblem.Absolute], and on Windows also a leading `\` or a drive such as `C:`; elsewhere
 * those are part of a name. Any other string is split at each `/`, and the first name [nameProblem] refuses is
 * [RelativePathProblem.BadName], so `a/../b` is `..` as [NameProblem.DotDot], `a//b` and `bin/` hold an empty name,
 * [NameProblem.Empty], and a `\` inside a name is [NameProblem.Separator] on Windows. The empty string is one empty
 * name, `BadName(0, "", Empty)`, and a name longer than 255 bytes in UTF-8 is [NameProblem.TooLong]. A drive after the
 * start, as in `sub/c:y`, is [NameProblem.DriveRelative] on Windows, and a name shaped like a write's leftover is
 * [NameProblem.LeftoverName]: [Writer] calls that make an entry refuse both, while those that read or remove one take
 * them.
 *
 * @param staged judges the last name as `nameProblem(staged = true)` does, so a path for one of the calls
 *   [MAX_STAGED_NAME_BYTES] lists is [NameProblem.TooLongToStage] when its last name is past it.
 */
public fun String.relativePathProblem(staged: Boolean = false): RelativePathProblem? {
    val lastNameIndex = count { it == '/' }
    return relativePathProblem { index, name -> name.nameProblem(staged = staged && index == lastNameIndex) }
}

/**
 * [String.relativePathProblem] for a name as the system holds it, such as one [Reader.list] gave: split at each `/`
 * the same way, each name judged by [OsString.nameProblem].
 */
public fun OsString.relativePathProblem(staged: Boolean = false): RelativePathProblem? {
    val lastNameIndex = namesBetweenSlashes().lastIndex
    return relativePathProblem { index, name -> name.nameProblem(staged = staged && index == lastNameIndex) }
}

/** [String.relativePathProblem], the units of the name at each index judged by [problemOf]. */
internal fun String.relativePathProblem(problemOf: (index: Int, name: OsString) -> NameProblem?): RelativePathProblem? {
    val texts = split('/')
    return OsString(this).relativePathProblem { index, name ->
        texts[index].unpairedSurrogateOrNull() ?: problemOf(index, name)
    }
}

/** [OsString.relativePathProblem], the name at each index judged by [problemOf]. */
internal fun OsString.relativePathProblem(
    problemOf: (index: Int, name: OsString) -> NameProblem?,
): RelativePathProblem? {
    if (!Path(this).startsInWorkingDirectory) return RelativePathProblem.Absolute
    namesBetweenSlashes().forEachIndexed { index, name ->
        problemOf(index, name)?.let { return RelativePathProblem.BadName(index, name, it) }
    }
    return null
}

private const val NUL_UNIT: Byte = 0

private const val SLASH_UNIT = '/'.code.toByte()

private const val BACKSLASH_UNIT = '\\'.code.toByte()

/** What [relativePathProblem] found in a string meant as a relative path. */
public sealed interface RelativePathProblem {
    /** The path starts at a root: a `/`, or on Windows also a `\` or a drive such as `C:`. */
    public data object Absolute : RelativePathProblem

    /**
     * The name at [index], counted from zero between the `/`s, is [name], which is no name for the [problem] given.
     * Printed, a [name] over 64 characters is cut there and followed by its length in bytes (WTF-8 on Windows), what
     * in it is not text is escaped, and a backslash is doubled.
     */
    public data class BadName(
        val index: Int,
        val name: OsString,
        val problem: NameProblem,
    ) : RelativePathProblem {
        override fun toString(): String =
            printed("BadName", "index" to index, "name" to name.cutToPrint(), "problem" to problem)
    }
}

/**
 * This path as an error prints it: its root with the separators it was written with, then its names between
 * separators, every name, the root's own included, [cutToPrint].
 */
internal fun Path.namesCutToPrint(): String {
    val names = components().mapNotNull { it.stepOrNull()?.cutToPrint() }
    return rootCutToPrint() + names.joinToString(hostFlavour.separator.toString())
}

/** This relative path as an error prints it: its names between `/`s, every name [cutToPrint], the path itself whole. */
internal fun OsString.namesCutToPrint(): String = namesBetweenSlashes().joinToString("/") { it.cutToPrint() }

/** This path's root as written, its separators as they are and each name in it, such as a UNC share, [cutToPrint]. */
private fun Path.rootCutToPrint(): String {
    val units = root().encodedBytes()
    return buildString {
        var start = 0
        for (end in 0..units.size) {
            if (end < units.size && !units[end].isSeparator(flavour)) continue
            if (end > start) append(OsString.fromSystemBytes(units.copyOfRange(start, end)).cutToPrint())
            if (end < units.size) append(units[end].toInt().toChar())
            start = end + 1
        }
    }
}

/**
 * This path with a leading `~` name replaced by [home], when the `~` stands alone or is followed by a separator. Any
 * other path is returned unchanged, including `~bob/x`, which names another user's home, so the result is relative
 * whenever this path was and did not start with `~`.
 */
public fun Path.expandTilde(home: Path): Path {
    if (components().firstOrNull() != Component.Normal(OsString("~"))) return this
    val rest = relativeToOrNull(Path("~")) ?: return this
    return if (rest.components().isEmpty()) home else home / rest
}

/**
 * The entry this path names, read by name alone: one ending in `.` names the folder that `.` is in, and one ending in
 * `..` the folder above that, so `a/b/..` names `a` whatever `b` is and whether or not it is there.
 */
internal fun Path.namedEntry(): Path {
    var level: Path? = withoutTrailingDotOrNull() ?: this
    var ups = 0
    while (level != null) {
        when (level.components().lastOrNull()) {
            Component.CurrentDir -> Unit
            Component.ParentDir -> ups++
            is Component.Normal -> if (ups > 0) ups-- else return level
            null -> break
            else -> return level
        }
        level = level.parentOrNull()
    }
    return if (ups == 0) Path(".") else Path("..", *Array(ups - 1) { ".." })
}

/**
 * This path read by its names alone: each `.` left out and each `..` taking away the name before it, a `..` at an
 * absolute path's root staying at the root. The filesystem is never touched, so a symlink is not resolved.
 */
internal fun Path.byNames(): Path {
    val kept = mutableListOf<OsString>()
    for (component in components()) {
        when {
            component is Component.Normal -> kept += component.name
            component != Component.ParentDir -> Unit
            kept.isNotEmpty() && kept.last() != PARENT_DIR -> kept.removeAt(kept.lastIndex)
            !hasRoot -> kept += PARENT_DIR
        }
    }
    val start = root()
    if (kept.isEmpty() && start.components().isEmpty()) return Path(".")
    return kept.fold(start) { path, name -> path.entry(name) }
}

/**
 * This relative path as a [Writer] takes a name: its names joined by `/`, without the leading `.` a path has before a
 * first name that reads as a drive, so a refusal tells of that name.
 */
internal fun Path.writerName(): OsString = steps().dropWhile { it == CURRENT_DIR }.joinedBySlashes()

/** This name, as [writerName] gives it, as the relative path it came from. */
internal fun OsString.asRelativePath(flavour: Flavour = hostFlavour): Path = Path("", flavour).entry(this)
