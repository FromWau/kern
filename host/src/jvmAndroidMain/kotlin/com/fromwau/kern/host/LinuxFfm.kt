package com.fromwau.kern.host

import com.fromwau.kern.text.InternalKernApi

/** A CPU whose Linux constants and struct layouts kern holds, with the name a JVM's `os.arch` gives it. */
@InternalKernApi
public enum class LinuxCpu(public val osArch: String) {
    X86_64("amd64"),
    Aarch64("aarch64"),
    ;

    public companion object {
        /** The CPU a JVM's `os.arch` of [osArch] names, or null for any other. */
        public fun fromOrNull(osArch: String?): LinuxCpu? = entries.firstOrNull { it.osArch == osArch }
    }
}

/** The CPU this JVM runs on, or null for one kern holds no layouts for. */
@InternalKernApi
public val currentLinuxCpu: LinuxCpu? by lazy { LinuxCpu.fromOrNull(System.getProperty("os.arch")) }

/**
 * Why a JVM on [os] with the CPU [osArch], as `os.arch` names it, cannot call Linux's libc as kern does, as far as
 * the system and CPU tell, or null.
 */
@InternalKernApi
public fun nativeUnavailable(
    os: HostOs,
    osArch: String?,
): NativeUnavailable? = when {
    os != HostOs.Linux -> NativeUnavailable.NotLinux
    LinuxCpu.fromOrNull(osArch) == null -> NativeUnavailable.UnsupportedCpu
    else -> null
}

/** [nativeUnavailable] for this process: never null on Android, whose runtime has no foreign function API. */
@InternalKernApi
public val nativeUnavailableHere: NativeUnavailable? by lazy {
    nativeUnavailable(hostOs, System.getProperty("os.arch"))
}
