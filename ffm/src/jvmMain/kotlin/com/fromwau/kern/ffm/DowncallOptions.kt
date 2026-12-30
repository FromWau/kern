package com.fromwau.kern.ffm

import com.fromwau.kern.text.InternalKernApi
import java.lang.foreign.Linker

/**
 * The options of a handle for [libcHandle]: one that [capturesErrno] takes a segment from [CapturedErrno.allocate] as
 * its first argument, and [firstVariadicArg] is the index of the first argument C declares as `...`, null for none.
 */
@InternalKernApi
public fun downcallOptions(
    capturesErrno: Boolean,
    firstVariadicArg: Int?,
): Array<Linker.Option> = listOfNotNull(
    if (capturesErrno) CapturedErrno.OPTION else null,
    firstVariadicArg?.let { Linker.Option.firstVariadicArg(it) },
).toTypedArray()
