package com.fromwau.kern.exec

import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.LinuxCpu
import com.fromwau.kern.host.NativeUnavailable
import com.fromwau.kern.host.nativeUnavailable
import com.fromwau.kern.host.nativeAccessRefused

/** Why this JVM cannot start children, or null when it can; worked out on the first start. */
internal val unableToStart: String? by lazy {
    unsupportedSystem(System.getProperty("os.name"), System.getProperty("os.arch")) ?: nativeAccessRefusal()
}

/**
 * Why a JVM on [osName] and [osArch] cannot start children, or null when it can: the constants and struct layouts
 * [startFfmChild] uses are those of x86_64 Linux.
 */
internal fun unsupportedSystem(osName: String?, osArch: String?): String? =
    when (nativeUnavailable(HostOs.of(osName), osArch)) {
        NativeUnavailable.NotLinux -> "starting a child on the JVM needs Linux, and this JVM runs on $osName"
        NativeUnavailable.UnsupportedCpu -> cpuRefusal(osArch)
        // kern's spawn helper is built for x86_64 alone. The system and CPU check never answers the other two.
        NativeUnavailable.NativeAccessDenied, NativeUnavailable.OldLibc, null ->
            if (LinuxCpu.fromOrNull(osArch) == LinuxCpu.X86_64) null else cpuRefusal(osArch)
    }

private fun cpuRefusal(osArch: String?): String =
    "starting a child on the JVM needs an x86_64 CPU, and this JVM runs on $osArch"

/** [NATIVE_ACCESS_DENIED] when [load], which loads the libc calls, is refused native access, else null. */
internal fun nativeAccessRefusal(load: () -> Unit = ::loadLibc): String? =
    if (nativeAccessRefused(load)) NATIVE_ACCESS_DENIED else null

internal const val NATIVE_ACCESS_DENIED: String =
    "this JVM denies kern native access, which starting a child needs: run it with --enable-native-access=ALL-UNNAMED"
