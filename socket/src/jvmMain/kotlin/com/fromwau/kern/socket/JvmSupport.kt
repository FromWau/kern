@file:OptIn(InternalKernApi::class)

package com.fromwau.kern.socket

import com.fromwau.kern.host.NativeUnavailable
import com.fromwau.kern.host.nativeUnavailableHere
import com.fromwau.kern.host.nativeAccessRefused
import com.fromwau.kern.text.InternalKernApi

/** Why this JVM cannot reach the system's sockets, or null when it can; worked out on the first use. */
internal val unableToReach: String? by lazy {
    when (nativeUnavailableHere) {
        NativeUnavailable.NotLinux ->
            "Unix sockets on the JVM need Linux, and this JVM runs on ${System.getProperty("os.name")}"
        NativeUnavailable.UnsupportedCpu -> "Unix sockets on the JVM need an x86_64 or aarch64 CPU, and this JVM " +
            "runs on ${System.getProperty("os.arch")}"
        // The system and CPU check never answers these: native access is tried below, and sockets need no statx.
        NativeUnavailable.NativeAccessDenied, NativeUnavailable.OldLibc, null -> nativeAccessRefusal()
    }
}

/** [NATIVE_ACCESS_DENIED] when loading the libc calls is refused native access, else null. */
private fun nativeAccessRefusal(): String? =
    if (nativeAccessRefused { val _ = LibC.reason(0) }) NATIVE_ACCESS_DENIED else null

internal const val NATIVE_ACCESS_DENIED: String =
    "this JVM denies kern native access, which Unix sockets need: run it with --enable-native-access=ALL-UNNAMED"
