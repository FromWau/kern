package com.fromwau.kern.path

import com.fromwau.kern.text.InternalKernApi
import kotlin.concurrent.Volatile

/**
 * A path as the system holds it, kept exactly as written, split into [components] by Rust's `std::path` rules for
 * its [flavour]: POSIX, or Windows with its prefixes and both separators.
 */
public class Path internal constructor(
    internal val units: ByteArray,
    @InternalKernApi public val flavour: Flavour,
) : Comparable<Path> {
    // No `lazy`, which makes a property reference at each read on JS. Volatile and no atomic, which would make each path
    // half as big again: a racing thread only parses the same units again.
    @Volatile
    private var parsedPath: ParsedPath? = null

    // Zero until computed, as `java.lang.String` caches its hash: a racing thread only computes it again.
    private var hash = 0

    /** Whether this path names the same entry from any working directory; on Windows it needs a prefix and a root. */
    public val isAbsolute: Boolean
        get() = parsed().let { it.hasRoot && (flavour == Flavour.Posix || it.prefix != null) }

    /** Whether this path starts at a root: `/`, or on Windows `\a`, `C:\a` and every prefix but a drive's. */
    public val hasRoot: Boolean
        get() = parsed().hasRoot

    /**
     * Whether this path is read from the working directory: no root and no prefix leads it, as `/` does, and on Windows
     * also `\` and a drive such as `C:`, whose `C:a` is read from that drive's own working directory.
     */
    @InternalKernApi
    public val startsInWorkingDirectory: Boolean
        get() = parsed().let { !it.hasRoot && it.prefix == null }

    /** Whether this path ends in a separator, which tells `a/` from `a`. */
    public val hasTrailingSeparator: Boolean
        get() = units.isNotEmpty() && isSeparator(units.last(), flavour, parsed().verbatim)

    /** The parts of this path, repeated and trailing separators skipped and each `.` dropped except a leading one. */
    public fun components(): List<Component> = parsed().components.map { it.copied() }

    /** The last component when it is a name: null for `""`, `.`, `..`, `a/..` and a root, `b` for `a/b/`. */
    public fun nameOrNull(): OsString? = parsed().lastName()?.copy()

    /** This path without its last component, null for `""`, a root or a prefix; the parent of `a` is `""`. */
    public fun parentOrNull(): Path? = parsed().parentEndOrNull()?.let { Path(units.copyOfRange(0, it), flavour) }

    /** This path, then each parent in turn. */
    public fun ancestors(): Sequence<Path> = generateSequence(this) { it.parentOrNull() }

    /** The name before its last dot: `a.tar` of `a.tar.gz`, all of `.bashrc` and `a`, null without a name. */
    public fun stemOrNull(): OsString? = nameOrNull()?.let(::stemOf)

    /** The name after its last dot: `gz` of `a.tar.gz`, `""` of `foo.`, null for `.bashrc` and `a`. */
    public fun extensionOrNull(): OsString? = nameOrNull()?.let(::extensionOf)

    /** Whether [base]'s components lead this path's: `/a/b` starts with `/a` and `/a/`, not with `/ab`. */
    public fun startsWith(base: Path): Boolean =
        flavour == base.flavour && parsed().components.matchedCountOrNull(base.parsed().components) != null

    /** Whether [child]'s components end this path's: `/a/b/c` ends with `b/c`, not with `bc`. */
    public fun endsWith(child: Path): Boolean = flavour == child.flavour &&
        parsed().components.asReversed().matchedCountOrNull(child.parsed().components.asReversed()) != null

    /**
     * The rest of this path below [base], as Rust's `strip_prefix` gives it: `b/c` of `/a/b/c` below `/a`, `../b` of
     * `/a/../b` below `/a`, null when [base] does not lead this path. A rest that starts with a name Windows would read
     * as a drive keeps it a name, where Rust does not: `.\c:y` of `x\c:y` below `x`. One that starts at a root keeps
     * one separator there, since two would start a network path: `\s\h` of `C:\\s\h` below `C:`.
     */
    public fun relativeToOrNull(base: Path): Path? {
        if (flavour != base.flavour) return null
        val parsed = parsed()
        val matched = parsed.components.matchedCountOrNull(base.parsed().components) ?: return null
        val start = parsed.restStart(matched, unitCount = units.size)
        val rest = Path(units.copyOfRange(start, maxOf(start, parsed.restEnd())), flavour)
        return when (parsed.components.getOrNull(matched)) {
            is Component.Normal -> rest.keptBelow()
            Component.Root -> if (matched > 0) rest.withOneLeadingSeparator() else rest
            else -> rest
        }
    }

    /**
     * This path with each `.` dropped and each `..` taking the name before it, or null when a `..` would climb above
     * the start, as Rust's `normalize_lexically`. Lexical only: across a symlink it is wrong, `a/link/..` gives `a`.
     * A name in a `\\?\` path is kept whole, as [components] reads it, where Rust splits it again at `/`:
     * `\\?\C:\a/..\b` stays as written, Rust gives `\\?\C:\b`. A name left at the start that Windows would read as a
     * drive stays a name: `x\..\c:y` gives `.\c:y`.
     */
    public fun normalizedOrNull(): Path? {
        val normalized = Path(parsed().normalizedUnitsOrNull(units, flavour) ?: return null, flavour)
        return if (startsInWorkingDirectory) normalized.keptBelow() else normalized
    }

    /**
     * This path with [child] appended as Rust's `push` does, a separator between unless this path is empty, ends in
     * one or is a bare drive: `a / "b"` is `a/b`, `a / ""` is `a/`, `C:` with `y` is `C:y`. An absolute [child]
     * replaces this path; on Windows a child with a prefix (`D:y`) replaces it too, and one with only a root (`\y`)
     * keeps this path's prefix. A child of a `\\?\` path is joined component by component, as there `/` does not
     * separate.
     */
    public operator fun div(child: Path): Path = pushed(child)

    /** This path with [child] appended, as `div` of a [Path]. */
    public operator fun div(child: String): Path = pushed(Path(child, flavour))

    /** This path with [child] appended, as `div` of a [Path]. */
    public operator fun div(child: OsString): Path = pushed(Path(child, flavour))

    /** This path with its name replaced by [name], or [name] appended when it has none, as Rust's `with_file_name`. */
    public fun withName(name: OsString): Path = (parsed().lastName()?.let { parentOrNull() } ?: this) / name

    /** This path with its name replaced by [name], as `withName` of an [OsString]. */
    public fun withName(name: String): Path = withName(OsString(name))

    /**
     * This path with the name's extension replaced by [extension], or removed when it is `""`; unchanged without a
     * name. A trailing separator goes: `a/b/` with `x` gives `a/b.x`. Follows Rust's `set_extension`: `a/..y` with
     * `md` gives `a/..md`, where Rust's `with_extension` gives `a/..`, and an [extension] holding a separator is
     * appended as written, where Rust panics.
     */
    public fun withExtension(extension: OsString): Path = extensionReplaced(extension)

    /** This path with the name's extension replaced by [extension], as `withExtension` of an [OsString]. */
    public fun withExtension(extension: String): Path = withExtension(OsString(extension))

    /** This path exactly as written. */
    public fun toOsString(): OsString = OsString(units.copyOf())

    /** This path as text, or null when it is not valid Unicode. */
    public fun toStringOrNull(): String? = units.exactTextOrNull()

    /** This path as text for people, each part that is not text shown as one U+FFFD. */
    override fun toString(): String = OsString(units).lossy(flavour)

    /** Equal when the components are, as Rust's `Path` compares: `a//b/` and `a/./b` equal `a/b`. */
    override fun equals(other: Any?): Boolean = other is Path &&
        flavour == other.flavour &&
        (units.contentEquals(other.units) || parsed().components == other.parsed().components)

    override fun hashCode(): Int {
        if (hash == 0) hash = 31 * flavour.ordinal + parsed().components.hashCode()
        return hash
    }

    /** Orders by flavour, then component by component as Rust's `Path` orders. */
    override fun compareTo(other: Path): Int = when {
        flavour != other.flavour -> flavour.compareTo(other.flavour)
        units.contentEquals(other.units) -> 0
        else -> compareComponents(parsed().components, other.parsed().components)
    }

    internal fun parsed(): ParsedPath = parsedPath ?: parse(units, flavour).also { parsedPath = it }
}

/** The path spelled by [text], kept as written; each lone surrogate is kept, NUL included. */
public fun Path(text: String): Path = Path(text, hostFlavour)

/** The path spelled by [name], such as a name from a listing or a link's target. */
public fun Path(name: OsString): Path = Path(name, hostFlavour)

/** [base] with each of [parts] appended in turn by `div`, so an absolute part replaces what came before. */
public fun Path(
    base: Path,
    vararg parts: String,
): Path = parts.fold(base) { path, part -> path / part }

/** The path spelled by [base] with each of [parts] appended in turn by `div`. */
public fun Path(
    base: String,
    vararg parts: String,
): Path = Path(Path(base), *parts)

/** The path spelled by [text] under the rules of [flavour]. */
@InternalKernApi
public fun Path(
    text: String,
    flavour: Flavour,
): Path = Path(text.toUnits(), flavour)

internal fun Path(
    name: OsString,
    flavour: Flavour,
): Path = Path(name.units.copyOf(), flavour)
