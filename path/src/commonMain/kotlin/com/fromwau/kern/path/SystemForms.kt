package com.fromwau.kern.path

import com.fromwau.kern.text.InternalKernApi

/** A copy of this path's units, for FFM's `cString(arena, bytes)` and WASI's memory. */
@InternalKernApi
public fun Path.encodedBytes(): ByteArray = units.copyOf()

/** This path's units and one NUL for a C call, or null when the units hold a NUL and C would cut the path there. */
@InternalKernApi
public fun Path.toCBytesOrNull(): ByteArray? = if (units.contains(0)) null else units + 0

/** This name's units and one NUL for a C call, or null when the units hold a NUL, as Rust's `CString::new` refuses. */
@InternalKernApi
public fun OsString.toCBytesOrNull(): ByteArray? = if (units.contains(0)) null else units + 0

/**
 * This name as the UTF-16 a Windows `W` call takes, each lone surrogate kept; `OsString(text)` turns it back when the
 * units are WTF-8, while other units, see [isRefusedAsNotWtf8], come out as another name.
 */
@InternalKernApi
public fun OsString.toWideString(): String = units.wtf8ToUtf16()

/**
 * Whether a call on [flavour] refuses this name as not WTF-8: on Windows, units that are not WTF-8, which only a record
 * read from a byte stream can hold, come out in [toWideString] as another name, each byte outside UTF-8 as U+FFFD and a
 * pair written as its two halves as that pair, so a Windows call would reach the file of that name. Every other
 * flavour takes any units.
 */
@InternalKernApi
public fun OsString.isRefusedAsNotWtf8(flavour: Flavour): Boolean = units.isRefusedAsNotWtf8(flavour)

/** [OsString.isRefusedAsNotWtf8] for a path, on its own flavour. */
@InternalKernApi
public fun Path.isRefusedAsNotWtf8(): Boolean = units.isRefusedAsNotWtf8(flavour)

/**
 * This path as the UTF-16 a Windows `W` call takes, lone surrogates kept; `Path(text, Flavour.Windows)` reads it back
 * when the units are WTF-8, while other units, see [isRefusedAsNotWtf8], come out as another path.
 */
@InternalKernApi
public fun Path.toWideString(): String = units.wtf8ToUtf16()

/**
 * This path with a backslash, each character that does not show and each byte that is not text escaped, one to one, as
 * Rust's `Debug` shows a path. So two different paths never print alike, and none can start a line of its own or reach
 * a terminal as an escape sequence: `caf\xE9`, `two\nlines`, `\u{1b}[31m`, and `C:\\a` on Windows.
 */
public fun Path.toEscapedString(): String = OsString(units).escaped(flavour)
