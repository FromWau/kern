package com.fromwau.kern.fs

import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.fromSystemBytes
import com.fromwau.kern.text.InternalKernApi

/** Whether this name is `.` or `..`, which name a folder or its parent rather than an entry. */
internal fun OsString.isDotName(): Boolean = this == CURRENT_DIR || this == PARENT_DIR

/** Whether this name is one kern's writes give the copies they leave, as [leftoversIn] reads names. */
internal fun OsString.isLeftoverName(): Boolean = leftoverParts() != null

/** This name's length in units: bytes on POSIX hosts, bytes of WTF-8 on Windows hosts. */
internal fun OsString.byteSize(): Int = encodedBytes().size

/** Whether this name's units start with those of [prefix]. */
internal fun OsString.startsWithText(prefix: String): Boolean {
    val units = encodedBytes()
    val start = OsString(prefix).encodedBytes()
    return units.size >= start.size && start.indices.all { units[it] == start[it] }
}

/** Whether this name's units end with those of [suffix]. */
internal fun OsString.endsWithText(suffix: String): Boolean {
    val units = encodedBytes()
    val end = OsString(suffix).encodedBytes()
    val offset = units.size - end.size
    return offset >= 0 && end.indices.all { units[offset + it] == end[it] }
}

/** The units of this name from [start] until [end], cut at ASCII, so a whole name stays whole on either flavour. */
internal fun OsString.slice(
    start: Int,
    end: Int,
): OsString = OsString.fromSystemBytes(encodedBytes().copyOfRange(start, end))

/** The names between the `/`s of this name as a [Writer] takes it, `a/b` giving `a` and `b`. */
internal fun OsString.namesBetweenSlashes(): List<OsString> {
    val units = encodedBytes()
    val names = mutableListOf<OsString>()
    var start = 0
    for (index in units.indices) {
        if (units[index] != SLASH) continue
        names += slice(start, index)
        start = index + 1
    }
    names += slice(start, units.size)
    return names
}

/** These names joined by `/`, as a [Writer] takes a name below its root. */
internal fun List<OsString>.joinedBySlashes(): OsString =
    if (isEmpty()) EMPTY_NAME else drop(1).fold(first()) { joined, name -> joined + "/" + name }

/** This path's last name, or the empty name when it ends in a root or `..`. */
@InternalKernApi
public fun Path.nameOrEmpty(): OsString = nameOrNull() ?: EMPTY_NAME

internal val EMPTY_NAME: OsString = OsString("")

private const val SLASH = '/'.code.toByte()

internal val CURRENT_DIR: OsString = OsString(".")

internal val PARENT_DIR: OsString = OsString("..")
