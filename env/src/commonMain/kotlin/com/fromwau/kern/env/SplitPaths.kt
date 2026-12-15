package com.fromwau.kern.env

import com.fromwau.kern.path.Flavour
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.fromSystemBytes
import com.fromwau.kern.path.hostFlavour
import com.fromwau.kern.text.InternalKernApi

/**
 * The paths a list variable such as `PATH` holds, as Rust's `std::env::split_paths` cuts it: at each `:`, or on a
 * Windows host at each `;` outside double quotes, which are dropped. An empty entry stays, as an empty [Path], which a
 * program search reads as the working folder. Each entry keeps the units of [paths], so a folder whose name is not
 * valid text is still that folder.
 *
 * ```kotlin
 * val folders = SystemVariables.getOs("PATH")?.let(::splitPaths).orEmpty()
 * ```
 */
public fun splitPaths(paths: OsString): List<Path> = splitPaths(paths, hostFlavour).map(::Path)

/** The entries of [paths] by [flavour]'s rule, as [splitPaths] cuts them. */
@InternalKernApi
public fun splitPaths(
    paths: OsString,
    flavour: Flavour,
): List<OsString> {
    val units = paths.encodedBytes()
    val entries = mutableListOf<OsString>()
    val entry = ArrayList<Byte>()
    var quoted = false
    // Each separator and quote is one ASCII byte, which no longer sequence of UTF-8 or WTF-8 holds.
    for (unit in units) {
        when {
            flavour == Flavour.Posix && unit == COLON -> entries += entry.cut()
            flavour == Flavour.Windows && unit == QUOTE -> quoted = !quoted
            flavour == Flavour.Windows && unit == SEMICOLON && !quoted -> entries += entry.cut()
            else -> entry += unit
        }
    }
    entries += entry.cut()
    return entries
}

/** The name these units spell, which are then cleared for the next entry. */
private fun ArrayList<Byte>.cut(): OsString = OsString.fromSystemBytes(toByteArray()).also { clear() }

private const val COLON = ':'.code.toByte()

private const val SEMICOLON = ';'.code.toByte()

private const val QUOTE = '"'.code.toByte()
