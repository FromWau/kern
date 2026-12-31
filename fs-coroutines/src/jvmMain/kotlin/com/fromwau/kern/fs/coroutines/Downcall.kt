package com.fromwau.kern.fs.coroutines

import com.fromwau.kern.ffm.CapturedErrno
import com.fromwau.kern.ffm.downcallOptions
import com.fromwau.kern.ffm.libcHandle
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_INT
import java.lang.foreign.ValueLayout.JAVA_LONG
import java.lang.invoke.MethodHandle

/**
 * Every C function fs-coroutines calls on the JVM. A GraalVM native image refuses a call whose [descriptor] and options
 * `reachability-metadata.json` in this module's resources does not list.
 *
 * @property capturesErrno whether the handle takes a segment from [CapturedErrno.allocate] as its first argument.
 * @property firstVariadicArg the index of the first argument C declares as `...`, or null where it declares none.
 */
internal enum class Downcall(
    private val symbol: String,
    val descriptor: FunctionDescriptor,
    val capturesErrno: Boolean = true,
    val firstVariadicArg: Int? = null,
) {
    INOTIFY_INIT1("inotify_init1", FunctionDescriptor.of(JAVA_INT, JAVA_INT)),
    EVENTFD("eventfd", FunctionDescriptor.of(JAVA_INT, JAVA_INT, JAVA_INT)),
    INOTIFY_ADD_WATCH("inotify_add_watch", FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS, JAVA_INT)),
    INOTIFY_RM_WATCH("inotify_rm_watch", FunctionDescriptor.of(JAVA_INT, JAVA_INT, JAVA_INT), capturesErrno = false),
    READ("read", FunctionDescriptor.of(JAVA_LONG, JAVA_INT, ADDRESS, JAVA_LONG)),
    POLL("poll", FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_LONG, JAVA_INT)),
    WRITE("write", FunctionDescriptor.of(JAVA_LONG, JAVA_INT, ADDRESS, JAVA_LONG), capturesErrno = false),
    CLOSE("close", FunctionDescriptor.of(JAVA_INT, JAVA_INT), capturesErrno = false),
    ;

    /** The function's handle, throwing `NoSuchElementException` where this C library lacks it. */
    fun bind(): MethodHandle = libcHandle(symbol, descriptor, *downcallOptions(capturesErrno, firstVariadicArg))
}
