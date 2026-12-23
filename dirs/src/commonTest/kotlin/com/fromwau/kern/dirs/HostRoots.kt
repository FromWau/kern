package com.fromwau.kern.dirs

import com.fromwau.kern.path.Flavour
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.hostFlavour

/**
 * [posix], an absolute POSIX path, spelled so this host calls it absolute too: on Windows below a share, since a root
 * there needs a prefix, and a share's has no `:` to split an XDG list at.
 */
internal fun absolute(posix: String): String = if (hostFlavour == Flavour.Windows) "//host/share$posix" else posix

/**
 * An absolute folder that is not there, on a local drive. Not spelled by [absolute]: on Windows that is a share, and
 * the first stat of a missing share waits about 2.7 s on the network (CI Windows run 50877647908).
 */
internal val missingLocalFolder: String = if (hostFlavour == Flavour.Windows) "C:/kern-nowhere/run" else "/nowhere/run"

/** The path [absolute] spells for [posix]. */
internal fun absolutePath(posix: String): Path = Path(absolute(posix))

/** An XDG list variable's value: [entries] joined at `:`, each absolute one spelled by [absolute]. */
internal fun xdgList(vararg entries: String): String =
    entries.joinToString(":") { if (it.startsWith("/")) absolute(it) else it }

/** These variables as a lookup that answers each value as the system would hold its text. */
internal fun Map<String, String>.lookup(): (String) -> OsString? = { name -> this[name]?.let(::OsString) }
