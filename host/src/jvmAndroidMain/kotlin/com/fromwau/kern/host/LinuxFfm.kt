package com.fromwau.kern.host

import com.fromwau.kern.text.InternalKernApi

/** What keeps a JVM from calling Linux's libc through the foreign function API with kern's constants and layouts. */
@InternalKernApi
public enum class LinuxFfmProblem {
    /** It does not run on Linux. */
    NotLinux,

    /** It runs on a CPU other than x86_64 or aarch64, whose constants and struct layouts kern does not hold. */
    UnsupportedCpu,
}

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

/** Why a JVM on [os] with the CPU [osArch], as `os.arch` names it, cannot call Linux's libc as kern does, or null. */
@InternalKernApi
public fun linuxFfmProblem(
    os: HostOs,
    osArch: String?,
): LinuxFfmProblem? = when {
    os != HostOs.Linux -> LinuxFfmProblem.NotLinux
    LinuxCpu.fromOrNull(osArch) == null -> LinuxFfmProblem.UnsupportedCpu
    else -> null
}

/** [linuxFfmProblem] for this process: never null on Android, whose runtime has no foreign function API. */
@InternalKernApi
public val currentLinuxFfmProblem: LinuxFfmProblem? by lazy { linuxFfmProblem(hostOs, System.getProperty("os.arch")) }
