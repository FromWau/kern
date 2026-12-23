package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.Component
import com.fromwau.kern.path.Flavour
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.WindowsPrefix
import com.fromwau.kern.path.toWideString
import kotlin.time.Instant

// The Windows decisions that need no Win32 call, kept in common so every target's tests reach them.

// FILETIME counts 100-nanosecond ticks since 1601-01-01, this many before the Unix epoch.
private const val TICKS_TO_UNIX_EPOCH = 116_444_736_000_000_000L
private const val TICKS_PER_SECOND = 10_000_000L
private const val NANOS_PER_TICK = 100L

/** FILETIME zero, Windows' own "no time", for a device or pipe that keeps none. */
internal val WINDOWS_NO_TIME: Instant = Instant.fromEpochSeconds(-TICKS_TO_UNIX_EPOCH / TICKS_PER_SECOND)

/** The instant [fileTime], counted in FILETIME's ticks since 1601, names. */
internal fun instantOfWindowsTicks(fileTime: Long): Instant {
    val ticks = fileTime - TICKS_TO_UNIX_EPOCH
    return Instant.fromEpochSeconds(ticks.floorDiv(TICKS_PER_SECOND), ticks.mod(TICKS_PER_SECOND) * NANOS_PER_TICK)
}

/**
 * [time] in FILETIME's ticks since 1601, or null where Windows cannot be given it: before 1601, too late for the ticks,
 * or zero, which SetFileTime reads as leave the time alone.
 */
internal fun windowsTicksOf(time: Instant): Long? {
    val seconds = time.epochSeconds + TICKS_TO_UNIX_EPOCH / TICKS_PER_SECOND
    val zero = seconds == 0L && time.nanosecondsOfSecond < NANOS_PER_TICK
    if (zero || seconds !in 0..<Long.MAX_VALUE / TICKS_PER_SECOND) return null
    return seconds * TICKS_PER_SECOND + time.nanosecondsOfSecond / NANOS_PER_TICK
}

/** The failure a Win32 call on [about] reported through the error [code] it left, led by that path. */
internal fun windowsFailure(
    code: UInt,
    about: Path,
): OsCallFailure = OsCallFailure(windowsCause(code, about), about, "windows error $code")

/**
 * The cause of the error [code] a Win32 call on [about] left. `ERROR_INVALID_NAME` on a name with a trailing separator
 * is [SystemCause.NotFound]: Windows answers it there for a name that is not a folder (MS-FSA 2.1.5.1), where POSIX
 * answers `ENOTDIR`. `ERROR_INVALID_REPARSE_DATA` is what [windowsLinkFailure] finds on [about], a link above the root
 * or links that go round, and [SystemCause.Other] where it finds neither, as for a damaged reparse point. Any other
 * code, and `ERROR_INVALID_NAME` on any other name, is what [SystemCause.ofWindowsError] says.
 */
internal fun windowsCause(
    code: UInt,
    about: Path,
): SystemCause = when {
    code == ERROR_INVALID_NAME && about.hasTrailingSeparator -> SystemCause.NotFound
    code == ERROR_INVALID_REPARSE_DATA -> about.windowsLinkFailure() ?: SystemCause.Other
    else -> SystemCause.ofWindowsError(code)
}

private const val ERROR_INVALID_NAME = 123u
private const val ERROR_INVALID_REPARSE_DATA = 4392u

/**
 * The full path [full], as `GetFullPathNameW` gives it, behind the `\\?\` prefix that lifts the 260-character limit:
 * `\\server\share` becomes `\\?\UNC\server\share`, and a path already verbatim or a device such as `\\.\COM3` keeps
 * its own prefix.
 */
internal fun verbatimOf(full: String): String = when {
    full.startsWith(VERBATIM_PREFIX) || full.startsWith("\\\\.\\") -> full
    full.startsWith("\\\\") -> VERBATIM_UNC_PREFIX + full.removePrefix("\\\\")
    else -> VERBATIM_PREFIX + full
}

/**
 * This Windows path spelled as Windows takes a name it is handed: `/` becomes `\`, except behind `\\?\`, where
 * Windows passes every unit on unchanged and only `\` separates, so `\\?\C:\a/b` names the one file `a/b`.
 */
internal fun Path.windowsSpelling(): String {
    val written = toWideString()
    return if (isVerbatim()) written else written.replace('/', '\\')
}

/**
 * The text Windows native stores as a link's [target]: its [windowsSpelling], and an absolute target of 260 units or
 * more, which Windows refuses as it is, with its dots resolved behind `\\?\`, as Node stores every absolute target.
 * A target rooted on no drive, `\name`, is absolute on the drive of the link, whose full path [linkFullPath] gives,
 * and is measured with that drive.
 */
internal fun storedLinkTarget(
    target: Path,
    linkFullPath: () -> String?,
): String {
    val spelled = target.windowsSpelling()
    if (target.isVerbatim()) return spelled
    val absolute = when {
        target.isAbsolute -> target
        target.isRootedOnNoDrive() -> linkFullPath()?.let(target::onDriveOf) ?: return spelled
        else -> return spelled
    }
    if (absolute.windowsSpelling().length < LEGACY_MAX_PATH) return spelled
    // Behind `\\?\` Windows takes `.` and `..` as names.
    val resolved = absolute.normalizedOrNull() ?: return spelled
    return verbatimOf(resolved.windowsSpelling())
}

private fun Path.isRootedOnNoDrive(): Boolean = components().firstOrNull() == Component.Root

/** This rooted path on the drive or share of the path [full] names. */
private fun Path.onDriveOf(full: String): Path {
    val drive = Path(full, flavour).root().windowsSpelling().trimEnd('\\')
    return Path(drive + windowsSpelling(), flavour)
}

/** Whether this path starts with the verbatim prefix `\\?\`, behind which Windows takes the name as written. */
internal fun Path.isVerbatim(): Boolean = when ((components().firstOrNull() as? Component.Prefix)?.prefix) {
    is WindowsPrefix.Verbatim, is WindowsPrefix.VerbatimDisk, is WindowsPrefix.VerbatimUnc -> true
    else -> false
}

/**
 * This real path in the form two of them are compared in: `\\?\C:\x` as `C:\x` and `\\?\UNC\server\share\x` as
 * `\\server\share\x`, so what is in a folder is told to be there in whichever form Windows named each. It is not for
 * a call, since Windows may read a name behind `\\?\` differently without it.
 */
internal fun Path.inOneForm(): Path {
    if (flavour != Flavour.Windows) return this
    val spelled = windowsSpelling()
    return when ((components().firstOrNull() as? Component.Prefix)?.prefix) {
        is WindowsPrefix.VerbatimDisk -> Path(spelled.removePrefix(VERBATIM_PREFIX), flavour)
        is WindowsPrefix.VerbatimUnc -> Path("\\\\" + spelled.removePrefix(VERBATIM_UNC_PREFIX), flavour)
        else -> this
    }
}

/**
 * This real path as a call takes it in a walk of [root]: behind `\\?\` where [root] is, since Windows drops the dot of
 * a name such as `a.` from the plain form and so reads another folder.
 */
internal fun Path.namedAs(root: Path): Path =
    if (root.isVerbatim()) Path(verbatimOf(windowsSpelling()), flavour) else this

/** Whether this real path is [folder] or below it, both compared [inOneForm]. */
internal fun Path.isAtOrBelow(folder: Path): Boolean = inOneForm().startsWith(folder.inOneForm())

/** The `FILE_ATTRIBUTE_*` bits fs decides on, by Windows' numbers. */
internal enum class WindowsAttribute(val bit: UInt) {
    READONLY(0x1u),
    DIRECTORY(0x10u),
    REPARSE_POINT(0x400u),
    ;

    /** Whether [attributes] has this bit. */
    fun isIn(attributes: UInt): Boolean = attributes and bit != 0u
}

/** The mode bits the C runtime reads a Windows file's read-only flag and kind as. */
private enum class WindowsMode(val bits: Int) {
    AllRead(0b100_100_100),
    AllWrite(0b010_010_010),
    AllExecute(0b001_001_001),
    OwnerWrite(0b010_000_000),
}

private val PROGRAM_EXTENSIONS = setOf("exe", "bat", "cmd", "com")

/**
 * The permission bits of an entry named [name] with [attributes], as the C runtime's stat reads them: readable by all,
 * writable unless read-only, and executable for a folder or a name Windows runs.
 */
internal fun modeOfWindowsAttributes(
    attributes: UInt,
    name: String,
): Int {
    var bits = WindowsMode.AllRead.bits
    if (!WindowsAttribute.READONLY.isIn(attributes)) bits = bits or WindowsMode.AllWrite.bits
    val runs = name.substringAfterLast('.', "").lowercase() in PROGRAM_EXTENSIONS
    if (WindowsAttribute.DIRECTORY.isIn(attributes) || runs) bits = bits or WindowsMode.AllExecute.bits
    return bits
}

/**
 * [attributes] with the read-only flag that the mode [bits] asks for, as the C runtime's chmod sets it: only the
 * owner's write bit counts.
 */
internal fun windowsAttributesFor(
    attributes: UInt,
    bits: Int,
): UInt {
    val readOnly = WindowsAttribute.READONLY.bit
    val writable = bits and WindowsMode.OwnerWrite.bits != 0
    return if (writable) attributes and readOnly.inv() else attributes or readOnly
}

/**
 * The type an entry's [attributes] give, with [ownType] a reparse point that [isLink] says stands for another entry
 * typed [FileType.Symlink].
 */
internal inline fun typeOfWindowsAttributes(
    attributes: UInt,
    ownType: Boolean,
    isLink: () -> Boolean,
): FileType = when {
    ownType && WindowsAttribute.REPARSE_POINT.isIn(attributes) && isLink() -> FileType.Symlink
    WindowsAttribute.DIRECTORY.isIn(attributes) -> FileType.Directory
    else -> FileType.Regular
}

/**
 * The verbatim drive path of [ntPath], an NT path such as `\Device\HarddiskVolume3\x`, through the first of [drives],
 * each drive letter with the NT device it stands for, whose device holds it: `\\?\C:\x`; null when none does.
 */
internal fun verbatimDrivePathOf(
    ntPath: String,
    drives: Map<Char, String>,
): String? {
    for ((val letter = key, val device = value) in drives.entries.sortedBy { it.key }) {
        val rest = ntPath.removePrefix(device)
        // Only at a name's end: \Device\HarddiskVolume3 does not hold \Device\HarddiskVolume30.
        if (rest != ntPath && (rest.isEmpty() || rest.startsWith('\\'))) return "$VERBATIM_PREFIX$letter:$rest"
    }
    return null
}

/**
 * Whether a file whose owner is [owner] is this process's: owned by its token's [user], or by the token's
 * [defaultOwner], which Windows makes the owner of what the process creates, such as Administrators for an elevated
 * administrator. [same] compares two owners.
 */
internal fun <Sid> ownedByToken(
    owner: Sid,
    user: Sid,
    defaultOwner: Sid,
    same: (Sid, Sid) -> Boolean,
): Boolean = same(owner, user) || same(owner, defaultOwner)
