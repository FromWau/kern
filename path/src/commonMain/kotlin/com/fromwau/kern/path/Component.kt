package com.fromwau.kern.path

/** One part of a [Path], as [Path.components] splits it. */
public sealed interface Component {
    /** A Windows prefix such as `C:` or `\\server\share`; never on the POSIX flavour. */
    public data class Prefix(public val prefix: WindowsPrefix) : Component

    /** The root separator, or on Windows the root a prefix other than a drive implies. */
    public data object Root : Component

    /** A leading `.`, the only `.` a path's components keep outside a verbatim (`\\?\`) path. */
    public data object CurrentDir : Component

    /** A `..`, kept as written and never resolved. */
    public data object ParentDir : Component

    /** A name. */
    public data class Normal(public val name: OsString) : Component
}

/** The prefix a Windows path starts with. */
public sealed interface WindowsPrefix {
    /** `C:`, its letter stored upper-case. */
    public data class Disk(public val letter: Char) : WindowsPrefix

    /** `\\server\share`. */
    public data class Unc(public val server: OsString, public val share: OsString) : WindowsPrefix

    /** A device such as `\\.\COM3`. */
    public data class DeviceNs(public val name: OsString) : WindowsPrefix

    /** `\\?\name`, after which only `\` separates. */
    public data class Verbatim(public val name: OsString) : WindowsPrefix

    /** `\\?\C:`, its letter stored upper-case. */
    public data class VerbatimDisk(public val letter: Char) : WindowsPrefix

    /** `\\?\UNC\server\share`. */
    public data class VerbatimUnc(public val server: OsString, public val share: OsString) : WindowsPrefix
}

/** This component with names of its own, so a caller never shares a path's. */
internal fun Component.copied(): Component = when (this) {
    is Component.Normal -> Component.Normal(name.copy())
    is Component.Prefix -> Component.Prefix(prefix.copied())
    Component.Root, Component.CurrentDir, Component.ParentDir -> this
}

private fun WindowsPrefix.copied(): WindowsPrefix = when (this) {
    is WindowsPrefix.Verbatim -> WindowsPrefix.Verbatim(name.copy())
    is WindowsPrefix.VerbatimUnc -> WindowsPrefix.VerbatimUnc(server.copy(), share.copy())
    is WindowsPrefix.DeviceNs -> WindowsPrefix.DeviceNs(name.copy())
    is WindowsPrefix.Unc -> WindowsPrefix.Unc(server.copy(), share.copy())
    is WindowsPrefix.VerbatimDisk, is WindowsPrefix.Disk -> this
}
