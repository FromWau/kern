package com.fromwau.kern.fs

import com.fromwau.kern.path.Component
import com.fromwau.kern.path.Flavour
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.endingAtName
import com.fromwau.kern.path.hostFlavour
import com.fromwau.kern.text.InternalKernApi

/**
 * The folder this path is in as it spells it, or null for a bare name, a root and `Path("")`, which name no folder to
 * make, open or watch.
 */
@InternalKernApi
public fun Path.folderOrNull(): Path? = parentOrNull()?.takeUnless { it.components().isEmpty() }

/** What this path is read from: the root of an absolute one, such as `/` or `D:\`. */
internal fun Path.root(): Path = ancestors().last()

/** The folder this path is in, `.` for a bare name. */
internal fun Path.folderOrDot(): Path = folderOrNull() ?: Path(".")

/** The name this component steps to in a lookup: a name, `.` or `..`; null for a prefix or a root. */
internal fun Component.stepOrNull(): OsString? = when (this) {
    is Component.Normal -> name
    Component.CurrentDir -> CURRENT_DIR
    Component.ParentDir -> PARENT_DIR
    is Component.Prefix, Component.Root -> null
}

/** The names a lookup of this path steps through, `.` and `..` included, from its root or its first name on. */
internal fun Path.steps(): List<OsString> = components().mapNotNull { it.stepOrNull() }

/** The names of this path below [base], as a lookup steps through them, or null when [base] does not lead it. */
internal fun Path.namesBelowOrNull(base: Path): List<OsString>? =
    if (startsWith(base)) steps().drop(base.steps().size) else null

/**
 * This path without the `.` written after its last name, which names that name's folder though [Path.components] drops
 * it; null when it does not end in `.` after a name.
 */
internal fun Path.withoutTrailingDotOrNull(): Path? =
    if (nameOrNull() != null && endsInDotName()) endingAtName() else null

/** Whether the last name as written is `.` or `..`, which [Path.components] drops or keeps as no name. */
internal fun Path.endsInDotName(): Boolean {
    val separators = if (hostFlavour == Flavour.Windows) "/\\" else "/"
    val last = toString().trimEnd { it in separators }.takeLastWhile { it !in separators }
    return OsString(last).isDotName()
}
