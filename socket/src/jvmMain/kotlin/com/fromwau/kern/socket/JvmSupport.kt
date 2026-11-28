@file:OptIn(InternalKernApi::class)

package com.fromwau.kern.socket

import com.fromwau.kern.host.LinuxFfmProblem
import com.fromwau.kern.host.currentLinuxFfmProblem
import com.fromwau.kern.text.InternalKernApi

/** Why this JVM cannot reach the system's sockets, or null when it can; worked out on the first use. */
internal val unableToReach: String? by lazy {
    when (currentLinuxFfmProblem) {
        LinuxFfmProblem.NotLinux ->
            "Unix sockets on the JVM need Linux, and this JVM runs on ${System.getProperty("os.name")}"
        LinuxFfmProblem.UnsupportedCpu -> "Unix sockets on the JVM need an x86_64 or aarch64 CPU, and this JVM " +
            "runs on ${System.getProperty("os.arch")}"
        null -> nativeAccessRefusal()
    }
}

/** [NATIVE_ACCESS_DENIED] when loading the libc calls is refused native access, else null. */
private fun nativeAccessRefusal(): String? = try {
    val _ = LibC.reason(0)
    null
} catch (_: IllegalCallerException) {
    NATIVE_ACCESS_DENIED
} catch (failure: ExceptionInInitializerError) {
    // The refusal thrown while LibC initialises arrives wrapped.
    if (failure.cause is IllegalCallerException) NATIVE_ACCESS_DENIED else throw failure
}

internal const val NATIVE_ACCESS_DENIED: String =
    "this JVM denies kern native access, which Unix sockets need: run it with --enable-native-access=ALL-UNNAMED"
