package com.fromwau.kern.path

import com.fromwau.kern.text.InternalKernApi
import kotlinx.cinterop.AutofreeScope
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.allocArrayOf

/** [path]'s units and one NUL in this scope's memory, for a libc call; the caller has refused a NUL in the units. */
@InternalKernApi
@ExperimentalForeignApi
public fun AutofreeScope.cPath(path: Path): CPointer<ByteVar> = cString(path.units)

/** [name]'s units and one NUL in this scope's memory, for a libc call; the caller has refused a NUL in the units. */
@InternalKernApi
@ExperimentalForeignApi
public fun AutofreeScope.cName(name: OsString): CPointer<ByteVar> = cString(name.units)

@ExperimentalForeignApi
private fun AutofreeScope.cString(units: ByteArray): CPointer<ByteVar> = allocArrayOf(units + 0)
