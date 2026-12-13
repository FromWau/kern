package com.fromwau.kern.exec

import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.LinuxCpu
import com.fromwau.kern.host.NativeUnavailable
import com.fromwau.kern.host.nativeAccessRefused
import com.fromwau.kern.host.nativeUnavailable

/** Why this JVM cannot start children, or null when it can; worked out on the first start. */
internal val unableToStart: NativeUnavailable? by lazy {
    unsupportedSystem(System.getProperty("os.name"), System.getProperty("os.arch"))
        ?: nativeAccessRefusal()
        ?: oldLibc(hasMemfdCreate = Libc.memfdCreate != null)
}

/**
 * Why a JVM on [osName] and [osArch] cannot start children, or null when it can: the constants and struct layouts
 * [FfmStarter] uses are those of x86_64 Linux.
 */
internal fun unsupportedSystem(osName: String?, osArch: String?): NativeUnavailable? =
    when (val unavailable = nativeUnavailable(HostOs.of(osName), osArch)) {
        NativeUnavailable.NotLinux, NativeUnavailable.UnsupportedCpu -> unavailable
        // kern's spawn helper is built for x86_64 alone. The system and CPU check never answers the others.
        NativeUnavailable.NativeAccessDenied,
        NativeUnavailable.OldLibc,
        NativeUnavailable.Browser,
        NativeUnavailable.Wasi,
        NativeUnavailable.NodeWithoutFfi,
        NativeUnavailable.FfiDenied,
        NativeUnavailable.NodeOnWindows,
        NativeUnavailable.NodeOnOtherSystem,
        NativeUnavailable.WasiWithoutTimeZones,
        NativeUnavailable.NoIntlOffsets,
        NativeUnavailable.NoWindowsIcu,
        null,
        ->
            if (LinuxCpu.fromOrNull(osArch) == LinuxCpu.X86_64) null else NativeUnavailable.UnsupportedCpu
    }

/** [NativeUnavailable.NativeAccessDenied] when [load], which loads the libc calls, is refused native access. */
internal fun nativeAccessRefusal(load: () -> Unit = ::loadLibc): NativeUnavailable? =
    if (nativeAccessRefused(load)) NativeUnavailable.NativeAccessDenied else null

/**
 * [NativeUnavailable.OldLibc] where the C library lacks memfd_create, as before glibc 2.27: there fs, which the spawn
 * helper's cache folder fallback writes through, answers Unsupported too.
 */
internal fun oldLibc(hasMemfdCreate: Boolean): NativeUnavailable? =
    if (hasMemfdCreate) null else NativeUnavailable.OldLibc
