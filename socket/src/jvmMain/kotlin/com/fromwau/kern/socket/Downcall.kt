package com.fromwau.kern.socket

import com.fromwau.kern.ffm.CapturedErrno
import com.fromwau.kern.ffm.downcallOptions
import com.fromwau.kern.ffm.libcHandle
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_INT
import java.lang.foreign.ValueLayout.JAVA_LONG
import java.lang.invoke.MethodHandle

/**
 * Every C function socket calls on the JVM. A GraalVM native image refuses a call whose [descriptor] and options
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
    SOCKET("socket", FunctionDescriptor.of(JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT)),
    SOCKETPAIR("socketpair", FunctionDescriptor.of(JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT, ADDRESS)),
    CONNECT("connect", FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS, JAVA_INT)),
    BIND("bind", FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS, JAVA_INT)),
    LISTEN("listen", FunctionDescriptor.of(JAVA_INT, JAVA_INT, JAVA_INT)),
    ACCEPT4("accept4", FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS, ADDRESS, JAVA_INT)),
    RECVMSG("recvmsg", FunctionDescriptor.of(JAVA_LONG, JAVA_INT, ADDRESS, JAVA_INT)),
    SENDMSG("sendmsg", FunctionDescriptor.of(JAVA_LONG, JAVA_INT, ADDRESS, JAVA_INT)),
    SHUTDOWN("shutdown", FunctionDescriptor.of(JAVA_INT, JAVA_INT, JAVA_INT)),
    FCNTL("fcntl", FunctionDescriptor.of(JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT), firstVariadicArg = 2),
    CLOSE("close", FunctionDescriptor.of(JAVA_INT, JAVA_INT), capturesErrno = false),
    WRITE("write", FunctionDescriptor.of(JAVA_LONG, JAVA_INT, ADDRESS, JAVA_LONG)),
    EVENTFD("eventfd", FunctionDescriptor.of(JAVA_INT, JAVA_INT, JAVA_INT)),
    EPOLL_CREATE1("epoll_create1", FunctionDescriptor.of(JAVA_INT, JAVA_INT)),
    EPOLL_CTL("epoll_ctl", FunctionDescriptor.of(JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT, ADDRESS)),
    EPOLL_WAIT("epoll_wait", FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS, JAVA_INT, JAVA_INT)),
    ;

    /** The function's handle, throwing `NoSuchElementException` where this C library lacks it. */
    fun bind(): MethodHandle = libcHandle(symbol, descriptor, *downcallOptions(capturesErrno, firstVariadicArg))
}
