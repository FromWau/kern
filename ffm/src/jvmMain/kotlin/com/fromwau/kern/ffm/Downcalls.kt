package com.fromwau.kern.ffm

import com.fromwau.kern.text.InternalKernApi
import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemoryLayout
import java.lang.foreign.MemorySegment
import java.lang.foreign.StructLayout
import java.lang.foreign.ValueLayout.JAVA_INT
import java.lang.invoke.MethodHandle

/**
 * The C library's [name] as a handle of [descriptor], throwing `NoSuchElementException` where the library lacks it.
 *
 * Inline because `downcallHandle` is restricted and the JDK checks native access against its caller's module: inlined,
 * that is the kern module making the call, so a module-path app grants native access to that module, never to ffm.
 */
@InternalKernApi
@Suppress("NOTHING_TO_INLINE")
public inline fun libcHandle(
    name: String,
    descriptor: FunctionDescriptor,
    vararg options: Linker.Option,
): MethodHandle {
    val linker = Linker.nativeLinker()
    return linker.downcallHandle(linker.defaultLookup().find(name).orElseThrow(), descriptor, *options)
}

/** [libcHandle], or null where the C library lacks [name]. */
@InternalKernApi
@Suppress("NOTHING_TO_INLINE")
public inline fun libcHandleOrNull(
    name: String,
    descriptor: FunctionDescriptor,
    vararg options: Linker.Option,
): MethodHandle? {
    val linker = Linker.nativeLinker()
    val symbol = linker.defaultLookup().find(name).orElse(null) ?: return null
    return linker.downcallHandle(symbol, descriptor, *options)
}

/**
 * The errno a call leaves: a handle made with [OPTION] takes a segment from [allocate] as its first argument, and
 * [of] reads the errno the call left there.
 */
@InternalKernApi
public object CapturedErrno {
    public val OPTION: Linker.Option = Linker.Option.captureCallState("errno")

    private val LAYOUT: StructLayout = Linker.Option.captureStateLayout()
    private val OFFSET: Long = LAYOUT.byteOffset(MemoryLayout.PathElement.groupElement("errno"))

    /** Room for one call's errno at a time. */
    public fun allocate(arena: Arena): MemorySegment = arena.allocate(LAYOUT)

    public fun of(state: MemorySegment): Int = state.get(JAVA_INT, OFFSET)
}
