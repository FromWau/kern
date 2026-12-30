package com.fromwau.kern.exec

import com.fromwau.kern.ffm.CapturedErrno
import com.fromwau.kern.ffm.downcallOptions
import com.fromwau.kern.ffm.libcHandle
import com.fromwau.kern.ffm.libcHandleOrNull
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_INT
import java.lang.foreign.ValueLayout.JAVA_LONG
import java.lang.invoke.MethodHandle

/**
 * Every C function exec calls on the JVM. A GraalVM native image refuses a call whose [descriptor] and options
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
    PIPE2("pipe2", FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT)),
    OPEN("open", FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT, JAVA_INT), firstVariadicArg = 2),
    FCNTL("fcntl", FunctionDescriptor.of(JAVA_INT, JAVA_INT, JAVA_INT, JAVA_LONG), firstVariadicArg = 2),
    EVENTFD("eventfd", FunctionDescriptor.of(JAVA_INT, JAVA_INT, JAVA_INT)),
    CLOSE("close", FunctionDescriptor.of(JAVA_INT, JAVA_INT), capturesErrno = false),
    READ("read", FunctionDescriptor.of(JAVA_LONG, JAVA_INT, ADDRESS, JAVA_LONG)),
    WRITE("write", FunctionDescriptor.of(JAVA_LONG, JAVA_INT, ADDRESS, JAVA_LONG)),
    POLL("poll", FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_LONG, JAVA_INT)),
    IOCTL("ioctl", FunctionDescriptor.of(JAVA_INT, JAVA_INT, JAVA_LONG, ADDRESS), firstVariadicArg = 2),
    WAITID("waitid", FunctionDescriptor.of(JAVA_INT, JAVA_INT, JAVA_INT, ADDRESS, JAVA_INT)),
    KILL("kill", FunctionDescriptor.of(JAVA_INT, JAVA_INT, JAVA_INT)),
    FACCESSAT("faccessat", FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS, JAVA_INT, JAVA_INT)),
    SOCKETPAIR("socketpair", FunctionDescriptor.of(JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT, ADDRESS)),
    RECVMSG("recvmsg", FunctionDescriptor.of(JAVA_LONG, JAVA_INT, ADDRESS, JAVA_INT)),

    // These answer their errno themselves.
    POSIX_SPAWN(
        "posix_spawn",
        FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, ADDRESS, ADDRESS, ADDRESS, ADDRESS),
        capturesErrno = false,
    ),
    FILE_ACTIONS_INIT("posix_spawn_file_actions_init", FunctionDescriptor.of(JAVA_INT, ADDRESS), capturesErrno = false),
    FILE_ACTIONS_DESTROY(
        "posix_spawn_file_actions_destroy",
        FunctionDescriptor.of(JAVA_INT, ADDRESS),
        capturesErrno = false,
    ),
    FILE_ACTIONS_ADD_DUP2(
        "posix_spawn_file_actions_adddup2",
        FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT, JAVA_INT),
        capturesErrno = false,
    ),

    // glibc 2.27 on.
    MEMFD_CREATE("memfd_create", FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT)),

    // glibc 2.34 on.
    FILE_ACTIONS_ADD_CLOSE_FROM(
        "posix_spawn_file_actions_addclosefrom_np",
        FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT),
        capturesErrno = false,
    ),
    ;

    /** The function's handle, throwing `NoSuchElementException` where this C library lacks it. */
    fun bind(): MethodHandle = libcHandle(symbol, descriptor, *downcallOptions(capturesErrno, firstVariadicArg))

    /** [bind], or null where this C library lacks the function. */
    fun bindOrNull(): MethodHandle? =
        libcHandleOrNull(symbol, descriptor, *downcallOptions(capturesErrno, firstVariadicArg))
}
