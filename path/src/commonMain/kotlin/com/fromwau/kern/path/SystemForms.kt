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

/** This name as the UTF-16 a Windows `W` call takes, each lone surrogate kept; `OsString(text)` turns it back. */
@InternalKernApi
public fun OsString.toWideString(): String = units.wtf8ToUtf16()

/** This path as the UTF-16 a Windows `W` call takes, lone surrogates kept; `Path(text, Flavour.Windows)` reads it. */
@InternalKernApi
public fun Path.toWideString(): String = units.wtf8ToUtf16()

/**
 * This path with a backslash and each byte that is not text escaped, one to one, as Rust's `Debug` shows a path, so two
 * different paths never print alike: `caf\xE9`, and `C:\\a` on Windows.
 */
public fun Path.toEscapedString(): String = OsString(units).escaped(flavour)
